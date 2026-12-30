# Consumer ProGuard / R8 rules shipped inside the :om7lib AAR
-keep class com.a0soft.gphone.om7ctl.om7.Om7Gimbal** { public *; }
-keep class com.a0soft.gphone.om7ctl.om7.Om7Logger** { *; }
-keep class com.a0soft.gphone.om7ctl.om7.ble.BleTransport** { *; }
-keep class com.a0soft.gphone.om7ctl.om7.ble.BlePermissionHelper { public *; }
-keep class com.a0soft.gphone.om7ctl.om7.protocol.GimbalSafetyGate** { *; }
-keep class com.a0soft.gphone.om7ctl.om7.control.** { *; }
