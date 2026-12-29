# unfr0zen Nest Zigbee for Hubitat

## Project Scope

This driver provides local Zigbee integration between unfr0zen-enabled Nest Learning Thermostats and Hubitat Elevation, without requiring Google cloud services, Home Assistant, or an MQTT broker.

For users running Hubitat as their primary home automation platform, this driver allows existing Nest thermostats to remain useful as locally controlled devices.

Unfr0zen also supports MQTT, which provides access to additional functionality, including weather information, advanced thermostat configuration, firmware updates, and extended diagnostics. Users requiring these features may benefit from running Home Assistant with MQTT alongside Hubitat. Zigbee and MQTT can operate concurrently.

This driver is intentionally focused on core thermostat control, sensor reporting, and basic display management.

## Before you install

- **European 2nd and 3rd generation units with a Heat Link:** using Zigbee takes over the radio that the thermostat uses for its wireless Heat Link connection. **If your heating is controlled over that wireless link, do not enable Zigbee**: the thermostat could lose control of the heating. Check the [unfr0zen documentation](https://unfr0zen.com/integrations/) for your wiring first.
- **No C wire:** a thermostat wired with R but no C wire joins as a sleepy end device. It does not repeat for other Zigbee devices, and commands can take up to about 5 seconds to arrive.
- **1st generation Nest Learning Thermostats** cannot use this driver, because unfr0zen has no Zigbee support for them.

## Version 0.5.0 — Beta

- New driver namespace, `JamesCorliss`. See [Upgrading](#upgrading-from-04-or-earlier) if you already use the driver.
- Import URL and Hubitat Package Manager manifest.
- Debug logging turns itself off after 30 minutes.

## Version 0.4 — Beta

New functionality:

- Occupancy reporting through the Hubitat Motion Sensor capability.
- Ambient light reporting in lux through the Illuminance Measurement capability.
- Internal battery voltage reporting.
- Backplate temperature reporting.
- Sensor availability status attributes.

## Testing and Known Limitations

- Bench-tested on a second-generation Nest Learning Thermostat with unfr0zen 0.6.5 and a Hubitat C-8 Pro. Heating and cooling setpoint reporting, humidity formatting and display brightness commands were checked on that setup.
- Tested on an installed third-generation Nest Learning Thermostat (Display-3.4).
- Supported thermostat modes have been observed to correspond to the installed HVAC wiring on the tested third-generation thermostat.
- Illuminance reporting is not supported by unfr0zen on the second-generation Nest.
- Occupancy and illuminance reporting may be delayed by several minutes, and unfr0zen keeps occupancy active for 15 minutes after motion. These sensors should not be relied upon for immediate-response automations.
- Backplate simulation mode may affect ambient light sensing, occupancy detection, and automatic display brightness.
- Not all thermostat generations or HVAC equipment configurations have been tested.

## Development Direction

The driver is intended to remain a lightweight, independent Hubitat integration. Future development will primarily focus on bug fixes, reliability, and compatibility rather than duplicating the extended functionality available through MQTT.

Community testing, issue reports, and contributions are welcome.

## How it works

A local Hubitat Elevation driver for Nest Learning Thermostats running [unfr0zen](https://unfr0zen.com/) with Zigbee enabled. It uses the thermostat's published [Zigbee protocol](https://unfr0zen.com/protocols/) through a Hubitat coordinator.

## Features

- Standard thermostat capabilities for temperature, operating mode, heating and cooling setpoints, and fan on/auto.
- Preserves independent heating and cooling setpoints. In Heat or Cool mode, unfr0zen reports the active target in both occupied setpoint attributes. The driver retains the last confirmed inactive target and labels it accordingly.
- Temperature, humidity, battery and operating-state reporting when these values are available from the thermostat.
- Manual screen brightness and automatic-brightness controls, with an optional preference to restore a chosen manual brightness when Auto is re-enabled.

## Installation

1. Use the upstream [unfr0zen instructions](https://unfr0zen.com/install/) to configure your thermostat with Zigbee.
2. Install the driver in one of these ways:
   - **Hubitat Package Manager:** choose **Install → From a URL** and enter `https://raw.githubusercontent.com/JamesCorliss/hubitat-unfr0zen-nest/main/packageManifest.json`.
   - **By hand:** open **Drivers Code → New Driver**, choose **Import**, enter `https://raw.githubusercontent.com/JamesCorliss/hubitat-unfr0zen-nest/main/Unfr0zen_Nest_Zigbee.groovy`, and save.
3. Join the thermostat to Hubitat as a Zigbee device.
4. Open the device page, select **unfr0zen Nest Zigbee** as the device Type, save the device, then run **Configure**. Use **Refresh** to request its current states.
5. Initialize both setpoints while the thermostat is in Off or Auto mode. Wait for each mode change to be confirmed before sending a setpoint.

The driver has no automatic pairing fingerprint. It can be manually selected for an existing thermostat device without deleting that device or its automation references.

### Upgrading from 0.4 or earlier

The namespace changed from `local` to `JamesCorliss`, so Hubitat treats this as a new driver. Keep the old driver until the switch is done:

1. Install 0.5.0 as a new driver, using either method above.
2. On the thermostat's device page, set **Type** to the new **unfr0zen Nest Zigbee** driver, save the device, and run **Configure**.
3. Check that the mode and setpoints are right, then delete the old driver from **Drivers Code**. Both have the same name, so check the namespace first.

The device and its automations stay in place.

## Setpoint behavior

In a single operating mode, the active setpoint is live and the inactive one is the last value independently read by the driver. The `heatingSetpointStatus` and `coolingSetpointStatus` attributes describe this explicitly. In Heat and Cool modes, writing the inactive setpoint would change the active target on unfr0zen, so the driver requires Off or Auto for such changes.

When using the brightness controls:

- **Set Screen Brightness:** enter a whole percentage from 0 to 100. A manual level turns Auto off.
- **Enable Auto Brightness:** restore automatic control.
- **Restore manual brightness whenever Auto is re-enabled:** optional device preference. When enabled, the driver reapplies the preferred brightness after detecting Auto. Leave it disabled if you want to manage brightness at the thermostat yourself.

Zigbee and MQTT can be enabled together in unfr0zen. See the project's [integration documentation](https://unfr0zen.com/integrations/) for other control options, including schedules and additional configuration through Home Assistant.

## Questions and feedback

Ask questions and share test results in the [Hubitat Community topic](https://community.hubitat.com/t/beta-unfr0zen-nest-zigbee-local-control-of-nest-learning-thermostats/168444).

## Reporting issues

Please include the thermostat generation, Nest firmware version, unfr0zen version, Hubitat platform version, and a description of the behavior. Logs for the relevant operation are helpful. Remove any credentials, network details, serial numbers or other personal information before posting logs.

The driver is an experimental community integration. Test the thermostat, its schedules, safety settings, connection recovery and real equipment operation before relying on an installation for heating or cooling. Disable any bench simulator before connecting real HVAC equipment.

## License and attribution

Distributed under the [MIT license](LICENSE). Developed with AI assistance and user bench testing.

Thanks to the unfr0zen developers for publishing their open-source firmware and protocol specification. This repository contains a separately developed Hubitat driver. Nest is a trademark of Google LLC. This community project is independent of Google, Hubitat and the unfr0zen project.
