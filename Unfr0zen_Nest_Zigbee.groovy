/* SPDX-License-Identifier: MIT */
/*
 * unfr0zen Nest Zigbee thermostat — beta driver, v0.5.0
 * Protocol: https://unfr0zen.com/protocols/
 *
 * Nest exposes the active target in both occupied setpoint attributes in
 * Heat or Cool. Preserve the last independently observed inactive target.
 * Initialize both targets in Off or Auto; never write to the inactive target
 * while in a single-mode state, since that would alter the active target.
 */

metadata {
    definition(
        name: "unfr0zen Nest Zigbee",
        namespace: "JamesCorliss",
        author: "James Corliss",
        importUrl: "https://raw.githubusercontent.com/JamesCorliss/hubitat-unfr0zen-nest/main/Unfr0zen_Nest_Zigbee.groovy"
    ) {
        capability "Actuator"
        capability "Thermostat"
        capability "TemperatureMeasurement"
        capability "RelativeHumidityMeasurement"
        capability "Battery"
        capability "MotionSensor"
        capability "IlluminanceMeasurement"
        capability "Refresh"
        capability "Configuration"
        attribute "heatingSetpointStatus", "string"
        attribute "coolingSetpointStatus", "string"
        attribute "screenBrightness", "number"
        attribute "screenBrightnessAuto", "enum", ["on", "off"]
        attribute "batteryVoltage", "number"
        attribute "backplateTemperature", "number"
        attribute "motionSensorStatus", "enum", ["awaiting report", "available", "unavailable"]
        attribute "illuminanceSensorStatus", "enum", ["awaiting report", "available", "unavailable"]
        command "setScreenBrightness", [[name: "Percent (0-100)", type: "NUMBER"]]
        command "enableAutoBrightness"
    }
    preferences {
        input name: "logEnable", type: "bool", title: "Enable debug logging (turns off after 30 minutes)", defaultValue: true
        input name: "restoreManualBrightness", type: "bool", title: "Restore manual brightness whenever Auto is re-enabled", defaultValue: false
        input name: "preferredBrightness", type: "number", title: "Preferred manual brightness (%)", range: "1..100", defaultValue: 66
    }
}

void installed() { configure() }

void updated() { configure() }

void configure() {
    if (state.nestDriverInitialized != true) {
        state.nestDriverInitialized = true
        state.heatingTarget = null
        state.coolingTarget = null
        event("heatingSetpointStatus", "unknown (initialize in Off or Auto)")
        event("coolingSetpointStatus", "unknown (initialize in Off or Auto)")
        // Prior driver values may be misleading. Wait for observations.
        device.deleteCurrentState("heatingSetpoint")
        device.deleteCurrentState("coolingSetpoint")
    }
    if (device.currentValue("motionSensorStatus") == null) event("motionSensorStatus", "awaiting report")
    if (device.currentValue("illuminanceSensorStatus") == null) event("illuminanceSensorStatus", "awaiting report")
    if (logEnable) runIn(1800, "logsOff", [overwrite: true])
    // unfr0zen reports changes by itself and ignores Configure Reporting, so
    // no reporting setup is needed. This poll is only a backstop.
    runEvery5Minutes("refresh")
    refresh()
}

void logsOff() {
    log.info "Debug logging disabled."
    device.updateSetting("logEnable", [value: "false", type: "bool"])
}

void refresh() {
    List<String> commands = thermostatRead()
    commands += zigbee.readAttribute(0x0202, 0x0000, [destEndpoint: 1], 200)
    commands += zigbee.readAttribute(0x0405, 0x0000, [destEndpoint: 1], 200)
    commands += zigbee.readAttribute(0x0001, [0x0020, 0x0021], [destEndpoint: 1], 200)
    // Thermostat Occupancy and endpoint 57 both represent the same state.
    commands += zigbee.readAttribute(0x0201, 0x0002, [destEndpoint: 1], 200)
    commands += zigbee.readAttribute(0x0402, 0x0000, [destEndpoint: 2], 200)
    // Endpoint 58 is optional (Gen 3 and Thermostat E only). An absent
    // endpoint may never answer; leave its sensor status awaiting a report.
    commands += zigbee.readAttribute(0x0400, 0x0000, [destEndpoint: 58], 200)
    commands += screenRead()
    transmit(commands)
}

private List<String> screenRead() {
    List<String> commands = zigbee.readAttribute(0x000D, 0x0055, [destEndpoint: 42], 200)
    commands += zigbee.readAttribute(0x0010, 0x0055, [destEndpoint: 43], 200)
    return commands
}

void refreshScreen() { transmit(screenRead()) }

private List<String> thermostatRead() {
    // Keep mode and targets in the same Read Attributes response. It is not
    // safe to interpret a stand-alone setpoint report using an older mode.
    zigbee.readAttribute(0x0201, [0x001C, 0x0012, 0x0011, 0x0000, 0x0029, 0x001B], [destEndpoint: 1], 200)
}

void requestSnapshot() { transmit(thermostatRead()) }

private void transmit(List<String> commands) {
    if (commands) {
        sendHubCommand(new hubitat.device.HubMultiAction(commands, hubitat.device.Protocol.ZIGBEE))
    }
}

void parse(String description) {
    if (logEnable) log.debug description
    if (!description.startsWith("read attr -")) return
    Map message = zigbee.parseDescriptionAsMap(description)
    if (!message) return
    String endpoint = message.endpoint?.toUpperCase()
    if (endpoint in ["2A", "2B"]) {
        parseScreen(message)
        return
    }
    if (!(endpoint in ["01", "02", "39", "3A"])) return

    Map<Integer, Integer> attributes = [:]
    List<Map> entries = [message]
    if (message.additionalAttrs) entries.addAll(message.additionalAttrs)
    entries.each { Map entry ->
        if (entry.attrInt != null && entry.value != null && (entry.value.toString() ==~ /[0-9a-fA-F]{1,4}/)) {
            attributes[(entry.attrInt as Integer)] = Integer.parseInt(entry.value.toString(), 16)
        }
    }

    // Keep backplate temperature distinct from the thermostat's room value.
    if (endpoint == "02" && message.clusterInt == 0x0402) {
        Integer temperature = signedTemperature(attributes[0x0000])
        if (temperature != null) publishTemperature("backplateTemperature", temperature)
    }
    if (endpoint == "39" && message.clusterInt == 0x0406) {
        parseOccupancy(attributes[0x0000])
    }
    if (endpoint == "3A" && message.clusterInt == 0x0400) {
        parseIlluminance(attributes[0x0000])
    }
    if (endpoint != "01") return

    switch (message.clusterInt) {
        case 0x0201:
            parseOccupancy(attributes[0x0002])
            parseThermostat(attributes, message.command == "0A" || message.command == "0a")
            break
        case 0x0202:
            if (attributes.containsKey(0x0000)) {
                event("supportedThermostatFanModes", '["auto","on"]')
                Integer mode = attributes[0x0000]
                if (mode in [0, 4, 5]) event("thermostatFanMode", mode == 4 ? "on" : "auto")
            }
            break
        case 0x0405:
            Integer humidity = attributes[0x0000]
            if (humidity != null && humidity <= 10000) {
                Integer percent = (humidity + 50).intdiv(100)
                event("humidity", percent, "%")
            }
            break
        case 0x0001:
            Integer battery = attributes[0x0021]
            if (battery != null && battery <= 200) event("battery", Math.round(battery / 2.0), "%")
            Integer voltage = attributes[0x0020]
            if (voltage != null && voltage < 0xFF) event("batteryVoltage", voltage / 10.0, "V")
            break
    }
}

private void parseOccupancy(Integer raw) {
    if (raw == null) return
    // This is occupancy inferred by Nest, not instantaneous PIR motion.
    // The thermostat controls when occupancy clears; do not impose a timer.
    if (raw in [0, 1]) {
        event("motion", (raw & 0x01) != 0 ? "active" : "inactive")
        event("motionSensorStatus", "available")
    } else {
        event("motionSensorStatus", "unavailable")
        device.deleteCurrentState("motion")
    }
}

private void parseIlluminance(Integer raw) {
    if (raw == null) return
    // 0xFFFF means no measurement; 0 is a valid reading below one lux.
    if (raw == 0xFFFF) {
        event("illuminanceSensorStatus", "unavailable")
        device.deleteCurrentState("illuminance")
        return
    }
    Long lux = raw == 0 ? 0L : Math.round(Math.pow(10.0, (raw - 1) / 10000.0))
    event("illuminance", lux, "lx")
    event("illuminanceSensorStatus", "available")
}

private void parseScreen(Map message) {
    if (message.attrInt != 0x0055 || message.value == null) return
    String value = message.value.toString()
    if (message.endpoint.equalsIgnoreCase("2A") && message.clusterInt == 0x000D) {
        // Hubitat's parsed FLOAT4 is a big-endian IEEE-754 hex string.
        if (value ==~ /[0-9a-fA-F]{8}/) {
            Float percent = Float.intBitsToFloat(Long.parseLong(value, 16).intValue())
            if (percent >= 0 && percent <= 100) event("screenBrightness", Math.round(percent), "%")
        }
    }
    if (message.endpoint.equalsIgnoreCase("2B") && message.clusterInt == 0x0010) {
        if (!(value ==~ /[0-9a-fA-F]{1,2}/)) return
        Integer auto = Integer.parseInt(value, 16)
        if (auto in [0, 1]) {
            state.screenAuto = (auto == 1)
            event("screenBrightnessAuto", auto == 1 ? "on" : "off")
            if (auto == 1 && restoreManualBrightness == true) runIn(1, "restoreScreenBrightness", [overwrite: true])
        }
    }
}

void setScreenBrightness(number) {
    if (number == null) return
    BigDecimal requested = number as BigDecimal
    if (requested < 0 || requested > 100 || requested != requested.intValue()) {
        log.warn "Screen brightness must be a whole percentage from 0 to 100."
        return
    }
    Integer percent = requested.intValue()
    // Endpoint 42, Analog Output / PresentValue, ZCL single-precision float.
    // Form the little-endian bytes explicitly to avoid Hubitat float packing
    // differences. Writing the brightness also turns endpoint 43 Auto off.
    String bits = Integer.toHexString(Float.floatToIntBits(percent.floatValue())).padLeft(8, "0")
    String bytes = [bits.substring(6, 8), bits.substring(4, 6), bits.substring(2, 4), bits.substring(0, 2)].join(" ")
    Integer sequence = ((state.screenSequence ?: 0) as Integer) + 1
    state.screenSequence = sequence % 256
    String zclSequence = Integer.toHexString(state.screenSequence as Integer).padLeft(2, "0")
    String command = "he raw 0x${device.deviceNetworkId} 1 0x2A 0x000D {10 ${zclSequence} 02 55 00 39 ${bytes}}"
    state.lastScreenWrite = now()
    transmit([command])
    runIn(2, "refreshScreen", [overwrite: true])
}

void enableAutoBrightness() {
    if (restoreManualBrightness == true) {
        log.warn "Turn off the Restore manual brightness preference before enabling Auto."
        return
    }
    transmit(zigbee.writeAttribute(0x0010, 0x0055, 0x10, 1, [destEndpoint: 43], 200))
    runIn(2, "refreshScreen", [overwrite: true])
}

void restoreScreenBrightness() {
    if (restoreManualBrightness != true || state.screenAuto != true) return
    // Prevent repeated writes if a delayed report still reports Auto, or if
    // the thermostat refused the previous command. Normal Refresh can retry.
    if (now() - (state.lastScreenWrite ?: 0) < 10000L) return
    Integer percent = (preferredBrightness ?: 66) as Integer
    if (percent in 1..100) setScreenBrightness(percent)
}

private void parseThermostat(Map<Integer, Integer> attributes, boolean spontaneousReport) {
    Integer temp = signedTemperature(attributes[0x0000])
    if (temp != null) publishTemperature("temperature", temp)

    Integer running = attributes[0x0029]
    if (running != null && running != 0xFFFF) {
        String operating = (running & 0x01) != 0 ? "heating" :
            (running & 0x02) != 0 ? "cooling" : (running & 0x04) != 0 ? "fan only" : "idle"
        event("thermostatOperatingState", operating)
    }

    Integer sequence = attributes[0x001B]
    if (sequence == 0) event("supportedThermostatModes", '["off","cool"]')
    if (sequence == 2) event("supportedThermostatModes", '["off","heat"]')
    if (sequence == 4) event("supportedThermostatModes", '["off","heat","cool","auto"]')

    String mode = [0: "off", 1: "auto", 3: "cool", 4: "heat", 5: "emergency heat"][attributes[0x001C]]
    Integer heat = signedTemperature(attributes[0x0012])
    Integer cool = signedTemperature(attributes[0x0011])

    // A mode and both setpoints must arrive together before updating the
    // target caches. Separate reports trigger an explicit read instead.
    if (mode != null && heat != null && cool != null) {
        applySnapshot(mode, heat, cool)
    } else if (attributes.containsKey(0x001C) || attributes.containsKey(0x0012) || attributes.containsKey(0x0011)) {
        if (mode != null) {
            state.confirmedMode = mode
            event("thermostatMode", mode)
        }
        if (spontaneousReport) runIn(2, "requestSnapshot", [overwrite: true])
    }
}

private void applySnapshot(String mode, Integer heat, Integer cool) {
    state.confirmedMode = mode
    if (state.pendingMode == mode) state.pendingMode = null
    event("thermostatMode", mode)

    if (mode in ["off", "auto", "heat", "emergency heat"]) state.heatingTarget = heat
    if (mode in ["off", "auto", "cool"]) state.coolingTarget = cool

    if (state.heatingTarget != null) publishTemperature("heatingSetpoint", state.heatingTarget as Integer)
    if (state.coolingTarget != null) publishTemperature("coolingSetpoint", state.coolingTarget as Integer)
    event("heatingSetpointStatus", mode == "cool" ? (state.heatingTarget == null ? "unknown" : "last confirmed") : "live")
    event("coolingSetpointStatus", mode in ["heat", "emergency heat"] ? (state.coolingTarget == null ? "unknown" : "last confirmed") : "live")

    if (mode in ["heat", "emergency heat"]) publishTemperature("thermostatSetpoint", heat)
    if (mode == "cool") publishTemperature("thermostatSetpoint", cool)
    // Hubitat has one thermostatSetpoint attribute. Represent the middle of
    // the active range in Auto and leave the last value displayed in Off.
    if (mode == "auto") publishTemperature("thermostatSetpoint", Math.round((heat + cool) / 2.0) as Integer)
}

private Integer signedTemperature(Integer raw) {
    if (raw == null || raw == 0x8000 || raw > 0xFFFF) return null
    raw >= 0x8000 ? raw - 0x10000 : raw
}

private void publishTemperature(String name, Integer centiC) {
    String scale = location.temperatureScale ?: "F"
    BigDecimal temperature = centiC / 100.0
    if (scale == "F") temperature = temperature * 9 / 5 + 32
    event(name, temperature.setScale(1, java.math.RoundingMode.HALF_UP), scale)
}

private void event(String name, Object value, String unit = null) {
    Map values = [name: name, value: value]
    if (unit) values.unit = unit
    sendEvent(values)
}

void setHeatingSetpoint(temperature) { writeTarget(0x0012, temperature as BigDecimal, ["off", "auto", "heat", "emergency heat"]) }
void setCoolingSetpoint(temperature) { writeTarget(0x0011, temperature as BigDecimal, ["off", "auto", "cool"]) }

private void writeTarget(Integer attribute, BigDecimal temperature, List<String> modes) {
    if (state.pendingMode != null && now() < (state.pendingUntil ?: 0)) {
        log.warn "Wait for the thermostat to confirm the new mode before changing its target."
        return
    }
    if (!(state.confirmedMode in modes)) {
        log.warn "Select Off or Auto before changing an inactive target. Current mode: ${state.confirmedMode ?: 'unknown'}."
        return
    }
    BigDecimal celsius = location.temperatureScale == "C" ? temperature : (temperature - 32) * 5 / 9
    Integer raw = Math.round(celsius.doubleValue() * 100) as Integer
    if (raw < 900 || raw > 3200) {
        log.warn "Setpoint outside the unfr0zen supported range (9–32 °C)."
        return
    }
    List<String> commands = zigbee.writeAttribute(0x0201, attribute, 0x29, raw, [destEndpoint: 1], 300)
    transmit(commands)
    runIn(2, "requestSnapshot", [overwrite: true])
}

void setThermostatMode(String mode) {
    Integer code = [off: 0, auto: 1, cool: 3, heat: 4, "emergency heat": 5][mode]
    if (code == null) return
    state.pendingMode = mode
    state.pendingUntil = now() + 10000L
    transmit(zigbee.writeAttribute(0x0201, 0x001C, 0x30, code, [destEndpoint: 1], 300))
    runIn(2, "requestSnapshot", [overwrite: true])
}

void off() { setThermostatMode("off") }
void heat() { setThermostatMode("heat") }
void cool() { setThermostatMode("cool") }
void auto() { setThermostatMode("auto") }
void emergencyHeat() { setThermostatMode("emergency heat") }

void setThermostatFanMode(String mode) {
    Integer code = [on: 4, auto: 5][mode]
    if (code == null) {
        log.warn "Only On and Auto fan modes are exposed by unfr0zen's Zigbee fan cluster."
        return
    }
    transmit(zigbee.writeAttribute(0x0202, 0x0000, 0x30, code, [destEndpoint: 1], 300))
    runIn(2, "refresh", [overwrite: true])
}

void fanOn() { setThermostatFanMode("on") }
void fanAuto() { setThermostatFanMode("auto") }
void fanCirculate() { setThermostatFanMode("circulate") }
void setSchedule(schedule) { log.warn "The deprecated Hubitat schedule command is not implemented." }
