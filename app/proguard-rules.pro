# Keep nothing special; the app uses no reflection-based serialization.
# Hidden-API reflection targets (BluetoothDevice.createL2capChannel on API 28) are
# resolved by name at runtime and are not affected by R8 on app classes.
