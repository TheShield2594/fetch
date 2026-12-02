package com.fetch.tv.ui.theme

import androidx.compose.ui.graphics.Color
import com.fetch.tv.ui.brand.BrandPalette

/** Fetch's colours as Compose colours; the values live in :shared's [BrandPalette]. */

object FetchPrimitives {
    val transparent = Color.Transparent
    val black = Color(BrandPalette.BLACK)
    val white = Color(BrandPalette.WHITE)
    val neutral950 = Color(BrandPalette.NEUTRAL_950)
    val neutral925 = Color(BrandPalette.NEUTRAL_925)
    val neutral900 = Color(BrandPalette.NEUTRAL_900)
    val neutral875 = Color(BrandPalette.NEUTRAL_875)
    val neutral850 = Color(BrandPalette.NEUTRAL_850)
    val neutral825 = Color(BrandPalette.NEUTRAL_825)
    val neutral800 = Color(BrandPalette.NEUTRAL_800)
    val neutral750 = Color(BrandPalette.NEUTRAL_750)
    val neutral700 = Color(BrandPalette.NEUTRAL_700)
    val neutral600 = Color(BrandPalette.NEUTRAL_600)
    val neutral500 = Color(BrandPalette.NEUTRAL_500)
    val neutral400 = Color(BrandPalette.NEUTRAL_400)
    val neutral450 = Color(BrandPalette.NEUTRAL_450)
    val neutral200 = Color(BrandPalette.NEUTRAL_200)
    val neutral100 = Color(BrandPalette.NEUTRAL_100)
    val red600 = Color(0xFFC62828)
    /**
     * A profile with no colour of its own, behind the splash and the profile picker: neutral,
     * not a blue the app uses nowhere else. Red stays for go, focus and here.
     */
    val profileNeutral = neutral700
    val blue500 = Color(0xFF1E88E5)
    val green700 = Color(0xFF2E7D32)
    val green300 = Color(0xFF66BB6A)
    val rating = Color(BrandPalette.RATING)
    val error = Color(BrandPalette.ERROR)
    val warning = Color(BrandPalette.WARNING)
    val success = Color(BrandPalette.SUCCESS)
    val info = Color(0xFF29B6F6)
    val torrent = Color(0xFF7E57C2)
    val premium = Color(0xFFFFD54F)
    val trakt = Color(BrandPalette.Marks.TRAKT)
    val tmdb = Color(BrandPalette.Marks.TMDB)
    val imdb = Color(BrandPalette.Marks.IMDB)
    val mdblist = Color(BrandPalette.Marks.MDBLIST)
}
