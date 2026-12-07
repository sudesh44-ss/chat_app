package com.nexa.app.presentation.chat.settings

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.nexa.app.R

data class WallpaperPreset(
    val id: String,
    val name: String,
    val backgroundBrush: Brush,
    @DrawableRes val drawableResId: Int? = null,
    val isDefault: Boolean = false
)

/**
 * Central catalog of NEXA Chat Wallpapers:
 * - Preserves the 5 classic Liquid Glass gradient presets (Default Glass, Midnight, Emerald, Amethyst, Graphite).
 * - Exposes all imported image wallpapers from `res/drawable-nodpi` (`nexa_wallpaper_*`) with readable names.
 */
object NexaWallpaperCatalog {

    private data class ImageWallpaperEntry(
        val id: String,
        val displayName: String,
        @DrawableRes val resId: Int,
        val fallbackColors: List<Color>
    )

    private val importedImages: List<ImageWallpaperEntry> = listOf(
        ImageWallpaperEntry("nexa_wallpaper_14138bd3530444841c4d9fde52ca420b", "Abyssal Navy", R.drawable.nexa_wallpaper_14138bd3530444841c4d9fde52ca420b, listOf(Color(0xFF0C1530), Color(0xFF14224A))),
        ImageWallpaperEntry("nexa_wallpaper_188fdc6f36cac8c8b95ecd07792c7e21", "Glacier Slate", R.drawable.nexa_wallpaper_188fdc6f36cac8c8b95ecd07792c7e21, listOf(Color(0xFF283A4A), Color(0xFF47637A))),
        ImageWallpaperEntry("nexa_wallpaper_2102219fc571c5e2f830847bb3ecafb4", "Arctic Horizon", R.drawable.nexa_wallpaper_2102219fc571c5e2f830847bb3ecafb4, listOf(Color(0xFF1E2D38), Color(0xFF365063))),
        ImageWallpaperEntry("nexa_wallpaper_26a56e31dd8d20cf32f6708f57f452b3", "Powder Frost", R.drawable.nexa_wallpaper_26a56e31dd8d20cf32f6708f57f452b3, listOf(Color(0xFF3E4C5C), Color(0xFF5D728A))),
        ImageWallpaperEntry("nexa_wallpaper_280bee9e017daa37ddce9137ea82fba5", "Terracotta Sand", R.drawable.nexa_wallpaper_280bee9e017daa37ddce9137ea82fba5, listOf(Color(0xFF4D3B32), Color(0xFF6E5346))),
        ImageWallpaperEntry("nexa_wallpaper_2ca39fab905ab2d3af280eabd2a8418f", "Ocean Depth", R.drawable.nexa_wallpaper_2ca39fab905ab2d3af280eabd2a8418f, listOf(Color(0xFF062C4E), Color(0xFF0A4477))),
        ImageWallpaperEntry("nexa_wallpaper_2f13bcf27b97f4db944524457f371c49", "Twilight Indigo", R.drawable.nexa_wallpaper_2f13bcf27b97f4db944524457f371c49, listOf(Color(0xFF1F2433), Color(0xFF353D56))),
        ImageWallpaperEntry("nexa_wallpaper_355c21133cd27b19c95b55bb460c4efe", "Bronze Dusk", R.drawable.nexa_wallpaper_355c21133cd27b19c95b55bb460c4efe, listOf(Color(0xFF54392B), Color(0xFF7A533F))),
        ImageWallpaperEntry("nexa_wallpaper_3eb88c3475c48b87cbf3e52d095ec38e", "Misty Teal", R.drawable.nexa_wallpaper_3eb88c3475c48b87cbf3e52d095ec38e, listOf(Color(0xFF2B3436), Color(0xFF435154))),
        ImageWallpaperEntry("nexa_wallpaper_45f06275d522f5ff13abe287a4eee168", "Cloud Ivory", R.drawable.nexa_wallpaper_45f06275d522f5ff13abe287a4eee168, listOf(Color(0xFF4A4B4D), Color(0xFF686A6E))),
        ImageWallpaperEntry("nexa_wallpaper_462a923a22e984092a93cd827e786a47", "Amber Gold", R.drawable.nexa_wallpaper_462a923a22e984092a93cd827e786a47, listOf(Color(0xFF5C4E1F), Color(0xFF8A7530))),
        ImageWallpaperEntry("nexa_wallpaper_4e4030e49c68b9c5e62f1b021e2e1c3f", "Steel Blue", R.drawable.nexa_wallpaper_4e4030e49c68b9c5e62f1b021e2e1c3f, listOf(Color(0xFF1B2736), Color(0xFF2E4055))),
        ImageWallpaperEntry("nexa_wallpaper_50d6583765fdb15e16afac52cf053d75", "Cobalt Dusk", R.drawable.nexa_wallpaper_50d6583765fdb15e16afac52cf053d75, listOf(Color(0xFF1F3052), Color(0xFF38558E))),
        ImageWallpaperEntry("nexa_wallpaper_584a6e1a1f873832c6485cb6f7261d7e", "Azure Mist", R.drawable.nexa_wallpaper_584a6e1a1f873832c6485cb6f7261d7e, listOf(Color(0xFF1E3B54), Color(0xFF376891))),
        ImageWallpaperEntry("nexa_wallpaper_5d561baf9449bb8d3cc0089e79db1444", "Lilac Haze", R.drawable.nexa_wallpaper_5d561baf9449bb8d3cc0089e79db1444, listOf(Color(0xFF4B454D), Color(0xFF6E6570))),
        ImageWallpaperEntry("nexa_wallpaper_5dfc7ede454a4e04342089e145d5e35d", "Jade Shadow", R.drawable.nexa_wallpaper_5dfc7ede454a4e04342089e145d5e35d, listOf(Color(0xFF203332), Color(0xFF3D5D5B))),
        ImageWallpaperEntry("nexa_wallpaper_5e6509dd8422979d21f1c597bd51ae17", "Sage Stone", R.drawable.nexa_wallpaper_5e6509dd8422979d21f1c597bd51ae17, listOf(Color(0xFF373A36), Color(0xFF565A54))),
        ImageWallpaperEntry("nexa_wallpaper_5f3b5b2aeb48d53d966cf8f66449bd79", "Espresso Velvet", R.drawable.nexa_wallpaper_5f3b5b2aeb48d53d966cf8f66449bd79, listOf(Color(0xFF2C1E20), Color(0xFF493538))),
        ImageWallpaperEntry("nexa_wallpaper_64841d3c2d611c8cdecd8a111939aae4", "Deep Ocean", R.drawable.nexa_wallpaper_64841d3c2d611c8cdecd8a111939aae4, listOf(Color(0xFF01192D), Color(0xFF022B4D))),
        ImageWallpaperEntry("nexa_wallpaper_6913de42f0e05649697e531349d3acd0", "Canyon Clay", R.drawable.nexa_wallpaper_6913de42f0e05649697e531349d3acd0, listOf(Color(0xFF5E3A30), Color(0xFF8C5647))),
        ImageWallpaperEntry("nexa_wallpaper_704aff750eddc56fff09e38c9e3916f4", "Charcoal Ash", R.drawable.nexa_wallpaper_704aff750eddc56fff09e38c9e3916f4, listOf(Color(0xFF2A2927), Color(0xFF4B4945))),
        ImageWallpaperEntry("nexa_wallpaper_704de7aecd96bb7196f54bb11775d9f2", "Sapphire Dusk", R.drawable.nexa_wallpaper_704de7aecd96bb7196f54bb11775d9f2, listOf(Color(0xFF25304A), Color(0xFF475880))),
        ImageWallpaperEntry("nexa_wallpaper_72fb93ac5c3346d9bc239931c39a2c58", "Olive Moss", R.drawable.nexa_wallpaper_72fb93ac5c3346d9bc239931c39a2c58, listOf(Color(0xFF35352E), Color(0xFF57574B))),
        ImageWallpaperEntry("nexa_wallpaper_7679603726762fdd62a3e6e7a99fa88d", "Pine Canopy", R.drawable.nexa_wallpaper_7679603726762fdd62a3e6e7a99fa88d, listOf(Color(0xFF183017), Color(0xFF2A5227))),
        ImageWallpaperEntry("nexa_wallpaper_8910070adb4b54ad704811c80c24078f", "Seafoam Slate", R.drawable.nexa_wallpaper_8910070adb4b54ad704811c80c24078f, listOf(Color(0xFF2E3B39), Color(0xFF4D625E))),
        ImageWallpaperEntry("nexa_wallpaper_8973a127e383350c1965358b8ec22d7b", "Copper Ember", R.drawable.nexa_wallpaper_8973a127e383350c1965358b8ec22d7b, listOf(Color(0xFF472C12), Color(0xFF784D22))),
        ImageWallpaperEntry("nexa_wallpaper_8b719615096e71fe540adbd90e92ef63", "Denim Night", R.drawable.nexa_wallpaper_8b719615096e71fe540adbd90e92ef63, listOf(Color(0xFF1A243B), Color(0xFF2C3B5E))),
        ImageWallpaperEntry("nexa_wallpaper_8d5cc24c7bce249f98a84acfd323a019", "Graphite Dust", R.drawable.nexa_wallpaper_8d5cc24c7bce249f98a84acfd323a019, listOf(Color(0xFF1F1A19), Color(0xFF312A28))),
        ImageWallpaperEntry("nexa_wallpaper_8e8c8feb333397f2103b01e924042c52", "Alabaster Cream", R.drawable.nexa_wallpaper_8e8c8feb333397f2103b01e924042c52, listOf(Color(0xFF52504B), Color(0xFF78756E))),
        ImageWallpaperEntry("nexa_wallpaper_8fcf56163f667d113ad329cc5e58f711", "Obsidian Shadow", R.drawable.nexa_wallpaper_8fcf56163f667d113ad329cc5e58f711, listOf(Color(0xFF161414), Color(0xFF282424))),
        ImageWallpaperEntry("nexa_wallpaper_99b42613106a7c87094978d5de8c65ad", "Caramel Earth", R.drawable.nexa_wallpaper_99b42613106a7c87094978d5de8c65ad, listOf(Color(0xFF574030), Color(0xFF826048))),
        ImageWallpaperEntry("nexa_wallpaper_9a345be2704b09c0dae6fb11f34dcfee", "Plum Noir", R.drawable.nexa_wallpaper_9a345be2704b09c0dae6fb11f34dcfee, listOf(Color(0xFF1F131E), Color(0xFF2D1D2C))),
        ImageWallpaperEntry("nexa_wallpaper_9e06439a24855b37e2cda924134a23ec", "Nordic Steel", R.drawable.nexa_wallpaper_9e06439a24855b37e2cda924134a23ec, listOf(Color(0xFF2F3845), Color(0xFF4D5B70))),
        ImageWallpaperEntry("nexa_wallpaper_a053b1ffed39b0c952a4fa3d4d490f09", "Warm Linen", R.drawable.nexa_wallpaper_a053b1ffed39b0c952a4fa3d4d490f09, listOf(Color(0xFF524938), Color(0xFF7A6D53))),
        ImageWallpaperEntry("nexa_wallpaper_a142d49e0f82e929a158912bb128de7d", "Silver Storm", R.drawable.nexa_wallpaper_a142d49e0f82e929a158912bb128de7d, listOf(Color(0xFF333238), Color(0xFF52505A))),
        ImageWallpaperEntry("nexa_wallpaper_a28d8ed96a8c05826af513736035b502", "Chestnut Bark", R.drawable.nexa_wallpaper_a28d8ed96a8c05826af513736035b502, listOf(Color(0xFF29180D), Color(0xFF412716))),
        ImageWallpaperEntry("nexa_wallpaper_a42c283313e5c5a89a3bcf7140701f01", "Glacier Blue", R.drawable.nexa_wallpaper_a42c283313e5c5a89a3bcf7140701f01, listOf(Color(0xFF2B3B42), Color(0xFF4A646E))),
        ImageWallpaperEntry("nexa_wallpaper_b73b125c05b62e655980d8f691de2425", "Blush Pearl", R.drawable.nexa_wallpaper_b73b125c05b62e655980d8f691de2425, listOf(Color(0xFF5C4F52), Color(0xFF857276))),
        ImageWallpaperEntry("nexa_wallpaper_b762b0c089542cb84fac02a21dd71e25", "Periwinkle Glow", R.drawable.nexa_wallpaper_b762b0c089542cb84fac02a21dd71e25, listOf(Color(0xFF323470), Color(0xFF4E51A8))),
        ImageWallpaperEntry("nexa_wallpaper_b86209ecb652da39b730ac7744af8e70", "Pitch Onyx", R.drawable.nexa_wallpaper_b86209ecb652da39b730ac7744af8e70, listOf(Color(0xFF0D0402), Color(0xFF1A0A06))),
        ImageWallpaperEntry("nexa_wallpaper_bbb5b3316afd66ca0cc7c3c1c0b9d430", "Porcelain Mist", R.drawable.nexa_wallpaper_bbb5b3316afd66ca0cc7c3c1c0b9d430, listOf(Color(0xFF454C4E), Color(0xFF6B7477))),
        ImageWallpaperEntry("nexa_wallpaper_c5dc0cfc6df1f250855708225d82ee94", "Rosewood Taupe", R.drawable.nexa_wallpaper_c5dc0cfc6df1f250855708225d82ee94, listOf(Color(0xFF4E3C3C), Color(0xFF755B5B))),
        ImageWallpaperEntry("nexa_wallpaper_c844fe3483a14b574e3627cb1b1b420b", "Marine Night", R.drawable.nexa_wallpaper_c844fe3483a14b574e3627cb1b1b420b, listOf(Color(0xFF1A2842), Color(0xFF283E65))),
        ImageWallpaperEntry("nexa_wallpaper_cc1e0d595424e01f0cbce9f441efd392", "Cobalt Sea", R.drawable.nexa_wallpaper_cc1e0d595424e01f0cbce9f441efd392, listOf(Color(0xFF04274A), Color(0xFF073E73))),
        ImageWallpaperEntry("nexa_wallpaper_cc437e9d5cbb384990b2fbbc0b503078", "Deep Fjord", R.drawable.nexa_wallpaper_cc437e9d5cbb384990b2fbbc0b503078, listOf(Color(0xFF0C1E2B), Color(0xFF143145))),
        ImageWallpaperEntry("nexa_wallpaper_d0a54042f2ec1efcf70bced56849448d", "Petal Whisper", R.drawable.nexa_wallpaper_d0a54042f2ec1efcf70bced56849448d, listOf(Color(0xFF544748), Color(0xFF7D6B6C))),
        ImageWallpaperEntry("nexa_wallpaper_d28eebeb1810fdf48ab962a2cbe4a26c", "Crimson Velvet", R.drawable.nexa_wallpaper_d28eebeb1810fdf48ab962a2cbe4a26c, listOf(Color(0xFF6B0915), Color(0xFFA60F21))),
        ImageWallpaperEntry("nexa_wallpaper_d74a48bf28bd37f5d58820fc517ae7ff", "Sky Horizon", R.drawable.nexa_wallpaper_d74a48bf28bd37f5d58820fc517ae7ff, listOf(Color(0xFF2D485E), Color(0xFF4B7699))),
        ImageWallpaperEntry("nexa_wallpaper_dbd380a9e020829955cd64c16c6e0482", "Prussian Blue", R.drawable.nexa_wallpaper_dbd380a9e020829955cd64c16c6e0482, listOf(Color(0xFF102440), Color(0xFF17355D))),
        ImageWallpaperEntry("nexa_wallpaper_def0d2cd98bf9c70d590c079fb40b5bf", "Umber Stone", R.drawable.nexa_wallpaper_def0d2cd98bf9c70d590c079fb40b5bf, listOf(Color(0xFF2B2524), Color(0xFF463E3D))),
        ImageWallpaperEntry("nexa_wallpaper_e3e1e13c33778c7af1616fced400c8f4", "Midnight Void", R.drawable.nexa_wallpaper_e3e1e13c33778c7af1616fced400c8f4, listOf(Color(0xFF000000), Color(0xFF0D0D12))),
        ImageWallpaperEntry("nexa_wallpaper_e4c12b95bd038f4acf4bc048407a1e12", "Slate Harbor", R.drawable.nexa_wallpaper_e4c12b95bd038f4acf4bc048407a1e12, listOf(Color(0xFF253338), Color(0xFF3E5259))),
        ImageWallpaperEntry("nexa_wallpaper_e509fce7431d4ec1c069cf709df72c02", "Orchid Plum", R.drawable.nexa_wallpaper_e509fce7431d4ec1c069cf709df72c02, listOf(Color(0xFF3E1C36), Color(0xFF67305A))),
        ImageWallpaperEntry("nexa_wallpaper_e5cf0fa48030835c62bde6ca7a25ffbe", "Stormy Pewter", R.drawable.nexa_wallpaper_e5cf0fa48030835c62bde6ca7a25ffbe, listOf(Color(0xFF333333), Color(0xFF525252))),
        ImageWallpaperEntry("nexa_wallpaper_e7cd86b3fa7064717d8492115bab8f1d", "Ice Mist", R.drawable.nexa_wallpaper_e7cd86b3fa7064717d8492115bab8f1d, listOf(Color(0xFF424B52), Color(0xFF687680))),
        ImageWallpaperEntry("nexa_wallpaper_e956a9a460bb7992794663d5af63df5f", "Indigo Night", R.drawable.nexa_wallpaper_e956a9a460bb7992794663d5af63df5f, listOf(Color(0xFF172233), Color(0xFF23334C))),
        ImageWallpaperEntry("nexa_wallpaper_eb536e73ff23e3ca1ec89ef56f5a96a6", "Dusty Mauve", R.drawable.nexa_wallpaper_eb536e73ff23e3ca1ec89ef56f5a96a6, listOf(Color(0xFF573B45), Color(0xFF825967))),
        ImageWallpaperEntry("nexa_wallpaper_ec2fd88748f210f7a9dc540151bde501", "Mahogany Dusk", R.drawable.nexa_wallpaper_ec2fd88748f210f7a9dc540151bde501, listOf(Color(0xFF33221F), Color(0xFF573B35))),
        ImageWallpaperEntry("nexa_wallpaper_f29ac662ef580ee016aff1d92ac3e2f7_1", "Velvet Noir", R.drawable.nexa_wallpaper_f29ac662ef580ee016aff1d92ac3e2f7_1, listOf(Color(0xFF1B2028), Color(0xFF2D3542))),
        ImageWallpaperEntry("nexa_wallpaper_f6493ca2275ed1db7b5be6ee98828b82", "Cerulean Depth", R.drawable.nexa_wallpaper_f6493ca2275ed1db7b5be6ee98828b82, listOf(Color(0xFF193763), Color(0xFF244E8C))),
        ImageWallpaperEntry("nexa_wallpaper_ff74b6c8338f5b5d6b60566a47f64e9b", "Lagoon Teal", R.drawable.nexa_wallpaper_ff74b6c8338f5b5d6b60566a47f64e9b, listOf(Color(0xFF07324D), Color(0xFF0A476C)))
    )

    fun buildPresets(isDark: Boolean): List<WallpaperPreset> {
        val base = listOf(
            WallpaperPreset(
                id = "default",
                name = "Default Glass",
                backgroundBrush = Brush.verticalGradient(
                    if (isDark) listOf(Color(0xFF000000), Color(0xFF121212))
                    else listOf(Color(0xFFFFFFFF), Color(0xFFF3F4F6))
                ),
                isDefault = true
            ),
            WallpaperPreset(
                id = "midnight",
                name = "Midnight",
                backgroundBrush = Brush.verticalGradient(
                    listOf(Color(0xFF050B14), Color(0xFF0A192F))
                )
            ),
            WallpaperPreset(
                id = "emerald",
                name = "Emerald",
                backgroundBrush = Brush.verticalGradient(
                    listOf(Color(0xFF021B14), Color(0xFF063327))
                )
            ),
            WallpaperPreset(
                id = "amethyst",
                name = "Amethyst",
                backgroundBrush = Brush.verticalGradient(
                    listOf(Color(0xFF180A22), Color(0xFF281139))
                )
            ),
            WallpaperPreset(
                id = "graphite",
                name = "Graphite",
                backgroundBrush = Brush.verticalGradient(
                    listOf(Color(0xFF1A1A1A), Color(0xFF262626))
                )
            )
        )

        val images = importedImages.map { item ->
            WallpaperPreset(
                id = item.id,
                name = item.displayName,
                backgroundBrush = Brush.verticalGradient(item.fallbackColors),
                drawableResId = item.resId
            )
        }
        return base + images
    }

    fun resolvePreset(wallpaperId: String?, isDark: Boolean): WallpaperPreset? {
        if (wallpaperId.isNullOrBlank() || wallpaperId == "default") return null
        val normalized = wallpaperId
            .replace("nexa_wallpaper_trashed_1798709586_f29ac662ef580ee016aff1d92ac3e2f7", "nexa_wallpaper_f29ac662ef580ee016aff1d92ac3e2f7_1")
            .replace("nexa_wallpaper_ff74b6c8338f5b5d6b60566a47f64e9b_1", "nexa_wallpaper_ff74b6c8338f5b5d6b60566a47f64e9b")
        return buildPresets(isDark).firstOrNull { it.id == normalized }
    }
}
