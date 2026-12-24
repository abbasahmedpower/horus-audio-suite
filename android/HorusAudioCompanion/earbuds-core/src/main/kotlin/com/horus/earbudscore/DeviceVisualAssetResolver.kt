package com.horus.earbudscore

/**
 * WP-03.03 4-Level Visual Asset Resolution Hierarchy & Bounded Cache Policy:
 * - Level D (User-provided local photo override)
 * - Level A (Verified bundled asset)
 * - Level B (Approved HTTPS allowlisted & SHA-256 verified downloaded asset)
 * - Level C (Form-factor-aware HORUS generic vector fallback)
 */
object DeviceVisualAssetResolver {
    private val ALLOWED_HTTPS_HOSTS = setOf(
        "upload.wikimedia.org",
        "commons.wikimedia.org",
    )

    fun isApprovedDownloadUrl(url: String?, expectedSha256: String?): Boolean {
        if (url.isNullOrBlank() || expectedSha256.isNullOrBlank()) return false
        if (!url.startsWith("https://")) return false
        if (expectedSha256.length != 64 || !expectedSha256.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return false
        }
        val host = url.removePrefix("https://").substringBefore("/").substringBefore(":").lowercase()
        return host in ALLOWED_HTTPS_HOSTS
    }

    fun resolve(
        model: EarbudModelDefinition?,
        component: VisualAssetComponent,
        userPhotoLocalPath: String? = null,
        cachedDownloadPath: String? = null,
        cachedDownloadSha256Valid: Boolean = false,
    ): DeviceVisualAsset {
        // Level D: User-provided local photo (stored locally only, never uploaded)
        if (!userPhotoLocalPath.isNullOrBlank()) {
            return DeviceVisualAsset(
                component = component,
                resolutionLevel = VisualAssetResolutionLevel.LEVEL_D_USER_PHOTO,
                resourceKeyOrPath = userPhotoLocalPath,
                license = "User Local Photo",
                isGenericFallback = false,
            )
        }

        // Level A: Verified bundled asset for exact component
        val bundled = model?.visualAssets?.firstOrNull {
            it.component == component && it.resolutionLevel == VisualAssetResolutionLevel.LEVEL_A_BUNDLED
        }
        if (bundled != null) return bundled

        // Level B: Approved downloaded asset (HTTPS allowlist + verified SHA-256)
        val approved = model?.visualAssets?.firstOrNull {
            it.component == component &&
                it.resolutionLevel == VisualAssetResolutionLevel.LEVEL_B_APPROVED_DOWNLOAD &&
                isApprovedDownloadUrl(it.sourceUrl, it.expectedSha256)
        }
        if (approved != null && !cachedDownloadPath.isNullOrBlank() && cachedDownloadSha256Valid) {
            return approved.copy(resourceKeyOrPath = cachedDownloadPath)
        }

        // Level C: Form-factor-aware HORUS vector fallback (never uses case image to represent earbuds)
        val vectorKey = when {
            component == VisualAssetComponent.OVER_EAR_HEADPHONE ||
                model?.formFactor == DeviceFormFactor.OVER_EAR_HEADPHONE -> "ic_earbuds_over_ear"
            else -> "ic_earbuds_generic"
        }
        return DeviceVisualAsset(
            component = component,
            resolutionLevel = VisualAssetResolutionLevel.LEVEL_C_VECTOR_FALLBACK,
            resourceKeyOrPath = vectorKey,
            license = "Bundled HORUS Original Vector (Apache-2.0)",
            isGenericFallback = true,
        )
    }
}
