package org.aerovision.hub

/** Current, aggregate device readiness. Never forwards error strings or other owners' identities. */
fun setupHealth(hub: HubApplication): List<SetupHealth> = buildList {
    val port = AndroidProvisioningWifi(hub)
    val link = port.link()
    when (link.state) {
        WifiLinkState.OFF -> add(SetupHealth("WIFI_OFF"))
        WifiLinkState.DISCONNECTED -> add(SetupHealth("WIFI_DISCONNECTED"))
        WifiLinkState.UNKNOWN -> add(SetupHealth("WIFI_STATUS_UNKNOWN", level = "INFO"))
        WifiLinkState.CONNECTED -> if (!link.internetAvailable) add(SetupHealth("INTERNET_UNAVAILABLE"))
    }
    port.capabilities().reason?.takeIf { it in setOf(WifiSetupError.PERMISSION_REQUIRED,
        WifiSetupError.LOCATION_REQUIRED, WifiSetupError.MANAGED_DEVICE_REQUIRED) }?.let { add(SetupHealth(it.name)) }
    val sources = hub.equipment.sources()
    if (sources.none { it.connected }) add(SetupHealth("NO_CONNECTED_DEVICE"))
    for (source in sources) if (source.address != null && !source.connected) add(SetupHealth(when (source.kind) {
        EquipmentKind.GLASSES -> "GLASSES_NOT_CONNECTED"; EquipmentKind.ATLAS -> "ATLAS_NOT_CONNECTED"; EquipmentKind.HR -> "HR_NOT_CONNECTED"
    }))
    if (!hub.clock.ready) add(SetupHealth("TIME_UNVERIFIED"))
    val state = hub.controller.state
    if (state.recordingError != null) add(SetupHealth("RECORDING_ERROR", "STORAGE", "ERROR"))
    if (state.configurationBusy) add(SetupHealth("CONFIGURATION_PENDING", level = "INFO"))
    if (hub.filesDir.usableSpace < RecordingWorker.RESERVED_BYTES) add(SetupHealth("STORAGE_LOW", "STORAGE", "ERROR"))
    hub.synchronization?.status?.let {
        if (it.blocked) add(SetupHealth("UPLOAD_BLOCKED", "CLOUD_UPLOAD", "ERROR", it.pending))
        else if (it.pending > 0) add(SetupHealth("UPLOAD_PENDING", "CLOUD_UPLOAD", "INFO", it.pending))
    }
}
