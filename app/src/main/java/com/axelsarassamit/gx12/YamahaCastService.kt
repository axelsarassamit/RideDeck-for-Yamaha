package com.axelsarassamit.gx12

import android.app.*
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.*
import app.pillion.core.*
import app.pillion.protocol.NaviLiteCodec
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File

/** Screen frames stay in memory and travel only to the explicitly selected paired CCU. */
class YamahaCastService : Service() {
    companion object {
        @JvmField @Volatile var status = "Ready to connect to a compatible Yamaha navigation dash."
        @JvmField @Volatile var active = false
        @JvmField @Volatile var sessionId = ""
        @JvmField @Volatile var automaticFallbackPending = false
        @JvmField @Volatile var autoReconnectPaused = false
        @JvmField @Volatile var connectedAddress = ""
        const val STOP = "ridebridge.STOP_CAST"
        @JvmStatic fun stop(context: android.content.Context) { context.startService(Intent(context,YamahaCastService::class.java).setAction(STOP)) }
    }
    private val main = Handler(Looper.getMainLooper())
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val lock = Any()
    @Volatile private var running = false
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var deadline = 0L
    private var worker: Thread? = null
    private var pendingRestart: Intent? = null
    private var pendingRestartId = 0
    private var dedicated = false
    @Volatile private var automatic = false
    private var waitingForFrameSince = 0L
    @Volatile private var imageRequested = true
    @Volatile private var receiverFailure: String? = null
    private val refreshTurnList = AtomicBoolean(false)
    @Volatile private var turnListRequested = false
    private var receiver: Thread? = null
    private var wake: RideSessionWakeLock? = null
    private val ackQueue = ArrayBlockingQueue<Int>(8)

    private fun diagnostic(message: String) {
        BikeDiagnostics.record(this, message)
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (RideAppExit.closed(this)) return RideAppExit.rejectQueuedStart(this,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (intent?.action == STOP) {
            RideBackgroundSession.castStopped(this); autoReconnectPaused = true; automatic = false; automaticFallbackPending = false
            running=false;active=false;worker?.interrupt();try { socket?.close() } catch(_: Exception) { }
            if(worker?.isAlive!=true){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(startId)}
            return START_NOT_STICKY
        }
        if(!running && worker?.isAlive==true) { pendingRestart=intent?.let { Intent(it) };pendingRestartId=startId;return START_STICKY }
        if (running || active) return START_STICKY
        autoReconnectPaused = false
        sessionId = intent?.getStringExtra("session") ?: if(intent == null) RideBackgroundSession.castSession(this) else "manual"
        automatic = if(intent == null) RideBackgroundSession.castAutomatic(this) else intent.getBooleanExtra("automatic",false)
        automaticFallbackPending = false
        val address = intent?.getStringExtra("device") ?: if(intent == null) RideBackgroundSession.castAddress(this) else null
        dedicated = true
        if (address == null) {
            RideBackgroundSession.castStopped(this)
            status = "Choose a paired Yamaha dash in Setup."
            automaticFallbackPending = automatic
            return RideAppExit.rejectQueuedStart(this,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("yamaha_cast", "Yamaha dash casting", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 1, Intent(this, YamahaCastService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val notice = Notification.Builder(this, "yamaha_cast")
                .setSmallIcon(android.R.drawable.ic_menu_compass).setContentTitle("RideDeck bike-only navigation")
                .setContentText("Yamaha dash \u2022 tap Stop to end sharing")
                .setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(22, notice,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(22, notice)
            running = true; active = true
            RideBackgroundSession.castStarted(this,address,automatic,sessionId)
            wake=RideSessionWakeLock(this,"bike_connection")
            // Custom images never replace the bike's native music player or navigation views.
            RidePreferences.prefs(this).edit().putString("dash_panel","map").apply()
            diagnostic("Session started automatic=$automatic renderer=MapLibre Android=${Build.VERSION.SDK_INT}")
            BikeDiagnostics.snapshot(this)
            status = "Connecting to the selected Yamaha dash\u2026"
            deadline = SystemClock.elapsedRealtime() + 20000
            watchdog.scheduleWithFixedDelay({
                val timedOutSocket=socket
                if (running && SystemClock.elapsedRealtime() > deadline) {
                    diagnostic("Watchdog timeout navigationRunning=${NativeNavigation.running} imageRequested=$imageRequested")
                    status = "Bike connection timed out. Retrying in the background."
                    deadline=SystemClock.elapsedRealtime()+60000
                    try { timedOutSocket?.close() } catch (_: Exception) { }
                }
            }, 1, 1, TimeUnit.SECONDS)
            worker = Thread({
                try {
                    while(running) {
                        waitingForFrameSince=0L;receiverFailure=null; imageRequested=true; turnListRequested=false; refreshTurnList.set(false); ackQueue.clear()
                        deadline=SystemClock.elapsedRealtime()+20000
                        wake?.start()
                        try { cast(address) } finally { wake?.stop() }
                        if(running) {
                            status="Bike disconnected. Retrying in 45 seconds."
                            deadline=SystemClock.elapsedRealtime()+60000
                            Thread.sleep(45000)
                        }
                    }
                } catch(_: InterruptedException) { Thread.currentThread().interrupt() }
                catch(error: Exception) { running=false; RideBackgroundSession.castStopped(this); status="Bike connection stopped. Open RideDeck to reconnect."; diagnostic("Connection worker failed exception=${error.javaClass.simpleName}") }
                finally { wake?.stop(); main.post {
                    val restart=pendingRestart;val restartId=pendingRestartId;pendingRestart=null;pendingRestartId=0
                    if(restart!=null)onStartCommand(restart,0,restartId) else { active=false;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf() }
                } }
            }, "RideDeckBluetooth").also { it.start() }
        } catch (_: Exception) {
            status = "Could not start sharing. Check nearby-device access and try again."
            automaticFallbackPending = automatic
            RideBackgroundSession.castStopped(this)
            return RideAppExit.rejectQueuedStart(this,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }
        return START_STICKY
    }

    private fun cast(address: String) {
        try {
            if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                running=false; RideBackgroundSession.castStopped(this)
                status="Nearby-device permission was revoked. Allow access to reconnect."
                error("Nearby-device permission was revoked")
            }
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: run { running=false; RideBackgroundSession.castStopped(this); status="Bluetooth is unavailable"; error(status) }
            check(adapter.isEnabled) { "Turn on Bluetooth before casting" }
            val device = adapter.bondedDevices.firstOrNull { it.address == address }
                ?: run { running=false; RideBackgroundSession.castStopped(this); status="Selected Yamaha is no longer paired"; error(status) }
            var attemptSocket: BluetoothSocket? = null
            val link = object : ByteChannel {
                override fun open() {
                    check(running)
                    val next = device.createInsecureRfcommSocketToServiceRecord(UUID.fromString("00007220-0000-1000-8000-00805f9b34fb"))
                    // Assign before blocking connect, so Stop and the timeout can always close it.
                    synchronized(lock) { if (!running) { next.close(); error("Stopped") }; socket = next; attemptSocket=next }
                    diagnostic("Bluetooth connect begin")
                    next.connect()
                    diagnostic("Bluetooth socket connected")
                }
                override fun read(buffer: ByteArray) = attemptSocket!!.inputStream.read(buffer)
                override fun write(bytes: ByteArray) { synchronized(lock) { attemptSocket!!.outputStream.write(bytes) } }
                override fun close() { attemptSocket?.close() }
            }
            status = "Connecting directly through Bluetooth..."
            check(running) { "Stopped" }
            diagnostic("Native frame source selected; no debugging connection")
            deadline = SystemClock.elapsedRealtime() + 20000
            link.open()
            val frames = FrameReader(link)
            diagnostic("Handshake begin")
            val size = Handshake(link, frames).perform()
            diagnostic("Authenticated; display ${size.width}x${size.height}")
            val googleMaps = true // Native MapLibre route destination commands.
            val places = RidePreferences.prefs(this)
            for ((service, key) in listOf(10 to "bike_home", 11 to "bike_work")) {
                val available = googleMaps && !places.getString(key, "").isNullOrBlank()
                link.write(NaviLiteCodec.build(6, service, 0, byteArrayOf(if (available) 1 else 0, 0)))
            }
            if(size.width != 480 || size.height !in listOf(234,240)) { running=false; RideBackgroundSession.castStopped(this); status="Unsupported NaviLite display size"; error(status) }
            connectedAddress = address
            YamahaBikeAutoConnect.connected(applicationContext, address)
            status = "Bike connected. Starting selected map on the bike display..."
            deadline = SystemClock.elapsedRealtime() + 30000
            NativeNavigation.resize(size.width, size.height)
            link.write(NativeDashNavigation.speedLimit(null)) // Clear the CCU's previous app/view sign before images.
            var activeList: List<BikePlace> = emptyList()
            receiver = Thread({
                try {
                    while (running) {
                        val incoming = frames.next()
                        if (incoming.serviceType == 80) {
                            if (incoming.frameType == 3 && incoming.payloadDataType == 0) {
                                when (incoming.payload.size) {
                                    2 -> ackQueue.offer((incoming.payload[0].toInt() and 255) or ((incoming.payload[1].toInt() and 255) shl 8))
                                    1 -> ackQueue.offer(-1) // Older CCUs acknowledge without a sequence.
                                    else -> diagnostic("Invalid image ACK bytes=${incoming.payload.size}")
                                }
                            }
                            continue
                        }
                        val content = DashContentCommand.contentType(incoming)
                        if (content != null) diagnostic("Content request service=${incoming.serviceType} content=$content")
                        if (content == 2) {
                            if (incoming.serviceType == 55) {
                                imageRequested = false
                                turnListRequested = true
                                refreshTurnList.set(true)
                                status = "Bike requested native Turn List."
                            } else {
                                turnListRequested = false
                                status = "Bike left Turn List."
                            }
                            continue
                        }
                        if (incoming.frameType == 1 && incoming.payloadDataType == 0 && incoming.serviceType == 55
                            && incoming.payload.size == 2 && incoming.payload[1].toInt() == 0 && incoming.payload[0].toInt() in listOf(3, 4)) {
                            imageRequested = false
                            val stations = incoming.payload[0].toInt() == 4
                            activeList = if (!googleMaps) emptyList() else if (stations) BikePlaces.freshStations() else BikePlaces.favorites(this)
                            val metadata = if (stations) 8 else 7
                            link.write(NaviLiteCodec.build(6, metadata, 1, byteArrayOf(activeList.size.toByte(), 0, 0)))
                            activeList.forEachIndexed { index, place -> link.write(NaviLiteCodec.build(6, if (stations) 99 else 98, 1, BikePlaces.listItem(index, place, stations))) }
                            diagnostic("Bike list sent kind=${if (stations) "stations" else "favorites"} items=${activeList.size}")
                            status = if (stations && activeList.isEmpty()) "Find stations in Customization first." else "Bike destination list ready."
                            continue
                        }
                        if (incoming.frameType == 1 && incoming.serviceType == 48 && incoming.payloadDataType == 1 && incoming.payload.size == 5) {
                            val item = (incoming.payload[0].toInt() and 255) or ((incoming.payload[1].toInt() and 255) shl 8)
                            val list = (incoming.payload[2].toInt() and 255) or ((incoming.payload[3].toInt() and 255) shl 8)
                            if (googleMaps && list == 0 && incoming.payload[4].toInt() == 1 && item in activeList.indices) {
                                runCatching { NativeNavigation.routeText(activeList[item].destination) }
                                    .onSuccess { diagnostic("Bike list destination forwarded index=$item"); imageRequested = true }
                                    .onFailure { diagnostic("Bike list route failure exception=${it.javaClass.simpleName}") }
                            } else { diagnostic("Unsupported bike list request list=$list item=$item routeOption=${incoming.payload[4]}"); status = "Use Start new route. Adding stops is not supported." }
                            continue
                        }
                        if (incoming.frameType == 1 && incoming.payloadDataType == 0 && incoming.serviceType in listOf(53, 54)
                            && incoming.payload.size in 1..2 && (incoming.payload.size == 1 || incoming.payload[1].toInt() == 0)) {
                            val key = if (incoming.serviceType == 53) "bike_home" else "bike_work"
                            val destination = places.getString(key, "") ?: ""
                            if (incoming.payload[0].toInt() == 1 && googleMaps && destination.isNotBlank() && NativeNavigation.frame("map") != null) {
                                runCatching { NativeNavigation.routeText(destination) }
                                    .onSuccess { diagnostic("Bike saved-place request service=${incoming.serviceType} forwarded"); status = "Starting saved destination on the bike." }
                                    .onFailure { diagnostic("Saved-place request could not be forwarded exception=${it.javaClass.simpleName}"); status = "Map is not ready for a destination. Try again in a moment." }
                            } else { diagnostic("Saved-place request unavailable service=${incoming.serviceType}"); status = "Set Home and Work coordinates in Customization." }
                            continue
                        }
                        if (incoming.frameType == 1 && incoming.payloadDataType == 0 && incoming.payload.isEmpty() && incoming.serviceType in listOf(51, 52)) {
                            runCatching { NativeNavigation.zoom(incoming.serviceType == 51) }
                                .onSuccess { diagnostic("Bike zoom gesture forwarded service=${incoming.serviceType}") }
                                .onFailure { diagnostic("Bike zoom unavailable exception=${it.javaClass.simpleName}") }
                            continue
                        }
                        if (googleMaps && incoming.frameType == 1 && incoming.serviceType == 49 && incoming.payloadDataType == 0 && incoming.payload.isEmpty()) {
                            runCatching { NativeNavigation.stopRoute() }
                                .onSuccess { link.write(NaviLiteCodec.build(6, 2, 0, byteArrayOf(0, 0))); diagnostic("Bike stop navigation forwarded") }
                                .onFailure { diagnostic("Bike stop navigation unavailable exception=${it.javaClass.simpleName}") }
                            continue
                        }
                        val action = DashContentCommand.classify(incoming)
                        if (incoming.serviceType != 65) diagnostic("RX type=${incoming.frameType} service=${incoming.serviceType} dataType=${incoming.payloadDataType} bytes=${incoming.payload.size} action=$action")
                        when (action) {
                            DashContentCommand.Action.START -> {
                                imageRequested = true
                                link.write(NativeDashNavigation.speedLimit(null))
                                deadline = SystemClock.elapsedRealtime() + 30000
                                link.write(NaviLiteCodec.build(6, 2, 0, byteArrayOf(if (NativeNavigation.dashRoute != null) 1 else 0, 0)))
                                link.write(NaviLiteCodec.build(6, 12, 0, byteArrayOf(1, 0)))
                                status = "Bike requested navigation images."
                            }
                            DashContentCommand.Action.STOP -> {
                                imageRequested = false
                                link.write(NativeDashNavigation.imageStopped())
                                status = "Bike paused navigation images. Open navigation on the bike to resume."
                            }
                            DashContentCommand.Action.IGNORE -> Unit
                        }
                    }
                } catch (e: Exception) {
                    if (running) { diagnostic("Receiver failed exception=${e.javaClass.simpleName} message=${e.message}"); receiverFailure = e.message ?: "Bike Bluetooth receiver disconnected" }
                }
            }, "RideDeckDashCommands").also { it.isDaemon = true; it.start() }
            var lastSummary = SystemClock.elapsedRealtime()
            var sentFrames = 0
            var sequence = 1
            var count = 0
            var started = SystemClock.elapsedRealtime()
            var lastNativeUpdate = 0L
            var lastRouteRevision: Int? = null
            var nativeStateSent = false
            var lastNightMode: Boolean? = null
            var lastZoomRevision:Long?=null
            while (running) {
                receiverFailure?.let { error(it) }
                deadline = SystemClock.elapsedRealtime() + 15000
                val currentTime = SystemClock.elapsedRealtime()
                val zoomState=NativeNavigation.zoomState()
                if(lastZoomRevision!=zoomState.revision) {
                    link.write(NativeDashNavigation.zoomLevel(zoomState.level))
                    lastZoomRevision=zoomState.revision
                    diagnostic("Bike zoom feedback level=${zoomState.level}")
                }
                val night=NativeNavigation.isNightMap()
                if(lastNightMode != night) {
                    link.write(NativeDashNavigation.dayNight(night)); lastNightMode=night
                    diagnostic("Navigation sun mode=${if(night) "night" else "day"}")
                }
                if (size.height == 234 && (refreshTurnList.get() || currentTime-lastNativeUpdate >= 1000)) {
                    link.write(NativeDashNavigation.speedLimit(BikeNavigationLayout.nativeSpeedLimit(imageRequested,NativeNavigation.currentSpeedLimitKph())))
                    val nav = NativeNavigation.dashRoute
                    val revisionChanged = !nativeStateSent || lastRouteRevision != nav?.revision
                    val forceList = refreshTurnList.getAndSet(false)
                    if (revisionChanged) {
                        link.write(NaviLiteCodec.build(6,2,0,byteArrayOf(if(nav != null) 1 else 0,0)))
                    }
                    if (revisionChanged || forceList) {
                        val turns = nav?.turns.orEmpty()
                        link.write(NativeDashNavigation.listSize(turns.size))
                        turns.forEachIndexed { index,turn -> link.write(NativeDashNavigation.listItem(index,turn)) }
                        diagnostic("Native turn list sent items=${turns.size} requested=$turnListRequested")
                    }
                    if (nav != null && nav.turns.isNotEmpty()) {
                        val index = nav.activeIndex.coerceIn(nav.turns.indices)
                        val turn = nav.turns[index]
                        val fix = NativeNavigation.location
                        val fresh = fix != null && SystemClock.elapsedRealtimeNanos()-fix.elapsedRealtimeNanos < 10_000_000_000L
                        link.write(NaviLiteCodec.build(6,13,0,byteArrayOf(if(fresh) 1 else 0,0)))
                        link.write(NativeDashNavigation.nextTurn(turn.sign,nav.nextMeters,if(fresh) turn.road.ifBlank { turn.instruction } else "Waiting for GPS"))
                        link.write(NativeDashNavigation.activeIndex(index))
                        if(fresh && nav.remainingMillis != null) {
                            val arrival=java.util.Calendar.getInstance().apply { timeInMillis=RouteTimeEstimator.arrivalMillis(System.currentTimeMillis(),nav.remainingMillis) }
                            link.write(NativeDashNavigation.arrivalTime(arrival.get(java.util.Calendar.HOUR_OF_DAY),arrival.get(java.util.Calendar.MINUTE)))
                        }
                    }
                    lastRouteRevision = nav?.revision
                    nativeStateSent = true
                    lastNativeUpdate = currentTime
                }
                if (!imageRequested) { Thread.sleep(100); continue }
                val sourceJpeg = NativeNavigation.frame("map")
                if (sourceJpeg == null) {
                    if (waitingForFrameSince == 0L) waitingForFrameSince = SystemClock.elapsedRealtime()
                    check(SystemClock.elapsedRealtime() - waitingForFrameSince < 30000) {
                        "No map frames. Reconnect bike display in Setup."
                    }
                    Thread.sleep(100); continue
                }
                waitingForFrameSince = 0L
                val jpeg = sourceJpeg
                val payload = byteArrayOf(3, sequence.toByte(), (sequence ushr 8).toByte()) + jpeg
                ackQueue.clear()
                link.write(NaviLiteCodec.build(6, 0, 1, payload))
                val ackDeadline = SystemClock.elapsedRealtime() + 10000
                while (running && imageRequested) {
                    receiverFailure?.let { error(it) }
                    val ack = ackQueue.poll(100, TimeUnit.MILLISECONDS)
                    if (ack == sequence || ack == -1) break
                    if (ack != null) diagnostic("Ignored stale image ACK sequence=$ack expected=$sequence")
                    check(SystemClock.elapsedRealtime() < ackDeadline) { "Bike did not acknowledge image sequence=$sequence within 10 seconds" }
                }
                sequence = (sequence + 1) and 65535; count++; sentFrames++
                if (SystemClock.elapsedRealtime() - lastSummary >= 10000) {
                    diagnostic("Stream frames=$sentFrames latestJpegBytes=${jpeg.size} imageRequested=$imageRequested")
                    lastSummary = SystemClock.elapsedRealtime()
                }
                val now = SystemClock.elapsedRealtime()
                if (now - started >= 1000) {
                    status = "Casting \u2022 ${size.width} \u00D7 ${size.height} \u2022 $count frames/s"
                    count = 0; started = now
                }
                Thread.sleep(100) // At most 10 frames/s, with dash acknowledgement for every frame.
            }
        } catch (e: SecurityException) {
            status = "Nearby-device permission was denied. Allow access and tap Cast again."
            running=false; RideBackgroundSession.castStopped(this)
        } catch (e: Exception) {
            if (running) status = "Casting stopped: " + (e.message ?: "Bluetooth connection lost")
        } finally {
            diagnostic(status)
            try { socket?.close() } catch(_: Exception) { }
            receiver?.interrupt()
            receiver?.join(1500)
            if(receiver?.isAlive == true) { running=false; RideBackgroundSession.castStopped(this); diagnostic("Receiver did not stop; reconnect paused") }
            connectedAddress = ""
            YamahaBikeAutoConnect.disconnected(applicationContext, address)
            receiver=null; socket=null
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) { RideAppExit.stop(this); super.onTaskRemoved(rootIntent) }

    override fun onDestroy() {
        val oldPeer = connectedAddress; connectedAddress = ""
        if (oldPeer.isNotBlank()) YamahaBikeAutoConnect.disconnected(applicationContext, oldPeer)
        running = false; active = false
        if (status.startsWith("Bike-only map") || status.startsWith("Connecting")) status = "Casting stopped."
        watchdog.shutdownNow()
        try { socket?.close() } catch (_: Exception) { }
        socket = null
        worker?.interrupt()
        receiver?.interrupt()
        wake?.close(); wake=null
        // The phone's navigation session can continue after the dashboard disconnects.
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
