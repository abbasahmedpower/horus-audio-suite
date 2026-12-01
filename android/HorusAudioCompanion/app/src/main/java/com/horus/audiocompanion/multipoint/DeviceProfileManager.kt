package com.horus.audiocompanion.multipoint

class DeviceProfileManager {
    private val profiles = mutableMapOf(
        ConnectionProfileType.ANDROID_WINDOWS to SavedHostProfile(
            ConnectionProfileType.ANDROID_WINDOWS, "Android Phone", "Windows Laptop"
        ),
        ConnectionProfileType.ANDROID_FEDORA to SavedHostProfile(
            ConnectionProfileType.ANDROID_FEDORA, "Android Phone", "Fedora Laptop"
        ),
        ConnectionProfileType.DUAL_ANDROID to SavedHostProfile(
            ConnectionProfileType.DUAL_ANDROID, "Android Phone 1", "Android Phone 2"
        ),
        ConnectionProfileType.WINDOWS_FEDORA to SavedHostProfile(
            ConnectionProfileType.WINDOWS_FEDORA, "Windows Laptop", "Fedora Laptop"
        ),
    )

    fun getProfile(type: ConnectionProfileType): SavedHostProfile = profiles.getValue(type)

    fun allProfiles(): List<SavedHostProfile> = profiles.values.toList()
}
