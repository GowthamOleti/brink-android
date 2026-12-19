package club.cred.brink

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.sqrt

/** One Discover rail Brink loads for itself: rows, or why there are none yet. */
internal data class BrinkDiscoverRail<T>(val rows: List<T>, val loading: Boolean = false, val failed: Boolean = false)

/**
 * A curated publisher shown in Discover's Networks row, matched by its iTunes artist names (iPhone
 * `PodcastNetworkCatalog`): multi-word aliases match inside the artist, single-word aliases must match exactly.
 */
internal data class BrinkPodcastNetwork(val id: String, val name: String, val searchTerm: String, val aliases: List<String>,
    @StringRes val tagline: Int? = null, @DrawableRes val logo: Int? = null, @StringRes val about: Int, val pinnedCollectionId: Long? = null,
    val exactArtist: Boolean = false, val primaryMarket: String = "US") {
    fun matches(artist: String): Boolean = matchesNormalized(normalize(artist))
    fun matchesNormalized(author: String): Boolean = author.isNotEmpty() && aliases.any { alias ->
        if (!exactArtist && ' ' in alias) author.contains(alias) else author == alias
    }
    companion object {
        fun normalize(raw: String) = raw.lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ")
    }
}

internal object BrinkPodcastNetworks {
    private val featured = listOf(
        BrinkPodcastNetwork("npr", "NPR", "NPR", listOf("npr"), R.string.brink_p15_network_npr,
            R.drawable.brink_network_npr, R.string.brink_network_about_npr, 290783428),
        BrinkPodcastNetwork("wondery", "Wondery", "Wondery", listOf("wondery"), R.string.brink_p15_network_wondery,
            R.drawable.brink_network_wondery, R.string.brink_network_about_wondery, 1546027998),
        BrinkPodcastNetwork("vox-media", "Vox Media", "Vox Media Podcast Network", listOf("vox media"), R.string.brink_p15_network_vox,
            R.drawable.brink_network_vox, R.string.brink_network_about_vox, 1799868725),
        BrinkPodcastNetwork("pushkin", "Pushkin Industries", "Pushkin Industries", listOf("pushkin industries", "pushkin"), R.string.brink_p15_network_pushkin,
            R.drawable.brink_network_pushkin, R.string.brink_network_about_pushkin),
        BrinkPodcastNetwork("ted", "TED", "TED", listOf("ted", "ted conferences", "ted conferences llc", "ted audio collective"), R.string.brink_p15_network_ted,
            R.drawable.brink_network_ted, R.string.brink_network_about_ted),
        BrinkPodcastNetwork("iheart", "iHeartPodcasts", "iHeartPodcasts", listOf("iheartpodcasts", "iheartradio", "iheart podcasts", "iheart"), R.string.brink_p15_network_iheart,
            R.drawable.brink_network_iheart, R.string.brink_network_about_iheart),
    )

    // Directory entries use exact artist names so similar publishers stay separate.
    private fun publisher(name: String, market: String, @DrawableRes logo: Int?, @StringRes about: Int,
        vararg aliases: String): BrinkPodcastNetwork {
        val key = BrinkPodcastNetwork.normalize(name)
        return BrinkPodcastNetwork(key.replace(' ', '-'), name, name, listOf(key) + aliases.map(BrinkPodcastNetwork::normalize),
            logo = logo, about = about, exactArtist = true, primaryMarket = market)
    }

    private val directory = listOf(
        publisher("BBC World Service", "GB", R.drawable.brink_network_bbc_world_service, R.string.brink_network_about_bbc_world_service),
        publisher("The New York Times", "US", R.drawable.brink_network_the_new_york_times, R.string.brink_network_about_the_new_york_times, "New York Times Opinion"),
        publisher("IVM Podcasts", "IN", R.drawable.brink_network_ivm_podcasts, R.string.brink_network_about_ivm_podcasts),
        publisher("The Ringer", "US", R.drawable.brink_network_the_ringer, R.string.brink_network_about_the_ringer),
        publisher("The Economist", "GB", R.drawable.brink_network_the_economist, R.string.brink_network_about_the_economist),
        publisher("The Guardian", "GB", R.drawable.brink_network_the_guardian, R.string.brink_network_about_the_guardian),
        publisher("Audiochuck", "US", R.drawable.brink_network_audiochuck, R.string.brink_network_about_audiochuck),
        publisher("Goalhanger", "GB", R.drawable.brink_network_goalhanger, R.string.brink_network_about_goalhanger),
        publisher("Bloomberg", "US", R.drawable.brink_network_bloomberg, R.string.brink_network_about_bloomberg),
        publisher("Financial Times", "GB", R.drawable.brink_network_financial_times, R.string.brink_network_about_financial_times),
        publisher("CBC", "CA", R.drawable.brink_network_cbc, R.string.brink_network_about_cbc, "CBC Podcasts"),
        publisher("The Athletic", "US", R.drawable.brink_network_the_athletic, R.string.brink_network_about_the_athletic),
        publisher("The Wall Street Journal", "US", R.drawable.brink_network_the_wall_street_journal, R.string.brink_network_about_the_wall_street_journal),
        publisher("History Hit", "GB", R.drawable.brink_network_history_hit, R.string.brink_network_about_history_hit),
        publisher("The Indian Express", "IN", R.drawable.brink_network_the_indian_express, R.string.brink_network_about_the_indian_express, "Express Audio"),
        publisher("Aaj Tak Radio", "IN", R.drawable.brink_network_aaj_tak_radio, R.string.brink_network_about_aaj_tak_radio),
        publisher("The Economic Times", "IN", R.drawable.brink_network_the_economic_times, R.string.brink_network_about_the_economic_times),
        publisher("The Ken", "IN", R.drawable.brink_network_the_ken, R.string.brink_network_about_the_ken),
        publisher("The Hindu", "IN", R.drawable.brink_network_the_hindu, R.string.brink_network_about_the_hindu),
        publisher("ThePrint", "IN", R.drawable.brink_network_theprint, R.string.brink_network_about_theprint),
        publisher("Desi Studios", "IN", R.drawable.brink_network_desi_studios, R.string.brink_network_about_desi_studios),
        publisher("BBC Hindi Radio", "IN", R.drawable.brink_network_bbc_hindi_radio, R.string.brink_network_about_bbc_hindi_radio),
        publisher("Zerodha", "IN", R.drawable.brink_network_zerodha, R.string.brink_network_about_zerodha),
        publisher("Finshots", "IN", R.drawable.brink_network_finshots, R.string.brink_network_about_finshots),
        publisher("BeerBiceps", "IN", R.drawable.brink_network_beerbiceps, R.string.brink_network_about_beerbiceps),
        publisher("The Core", "IN", R.drawable.brink_network_the_core, R.string.brink_network_about_the_core),
        publisher("BBC Radio 4", "GB", R.drawable.brink_network_bbc_radio_4, R.string.brink_network_about_bbc_radio_4),
        publisher("BBC News", "GB", R.drawable.brink_network_bbc_news, R.string.brink_network_about_bbc_news),
        publisher("BBC Radio 5 Live", "GB", R.drawable.brink_network_bbc_radio_5_live, R.string.brink_network_about_bbc_radio_5_live),
        publisher("BBC Radio", "GB", R.drawable.brink_network_bbc_radio, R.string.brink_network_about_bbc_radio),
        publisher("BBC", "GB", R.drawable.brink_network_bbc, R.string.brink_network_about_bbc),
        publisher("Global", "GB", R.drawable.brink_network_global, R.string.brink_network_about_global),
        publisher("NOISER", "GB", R.drawable.brink_network_noiser, R.string.brink_network_about_noiser),
        publisher("The Times", "GB", R.drawable.brink_network_the_times, R.string.brink_network_about_the_times),
        publisher("The Telegraph", "GB", R.drawable.brink_network_the_telegraph, R.string.brink_network_about_the_telegraph),
        publisher("Audio Always", "GB", R.drawable.brink_network_audio_always, R.string.brink_network_about_audio_always),
        publisher("Platform Media", "GB", R.drawable.brink_network_platform_media, R.string.brink_network_about_platform_media),
        publisher("Tall or Nothing", "GB", null, R.string.brink_network_about_tall_or_nothing),
        publisher("The Overlap", "GB", R.drawable.brink_network_the_overlap, R.string.brink_network_about_the_overlap),
        publisher("Casefile Presents", "AU", R.drawable.brink_network_casefile_presents, R.string.brink_network_about_casefile_presents),
        publisher("Stak", "GB", R.drawable.brink_network_stak, R.string.brink_network_about_stak),
        publisher("Plosive", "GB", R.drawable.brink_network_plosive, R.string.brink_network_about_plosive),
        publisher("Ranga Bee", "GB", R.drawable.brink_network_ranga_bee, R.string.brink_network_about_ranga_bee),
        publisher("ABC News", "US", R.drawable.brink_network_abc_news, R.string.brink_network_about_abc_news),
        publisher("NBC News", "US", R.drawable.brink_network_nbc_news, R.string.brink_network_about_nbc_news),
        publisher("CNBC", "US", R.drawable.brink_network_cnbc, R.string.brink_network_about_cnbc),
        publisher("Apple News", "US", R.drawable.brink_network_apple_news, R.string.brink_network_about_apple_news),
        publisher("WNYC Studios", "US", R.drawable.brink_network_wnyc_studios, R.string.brink_network_about_wnyc_studios),
        publisher("The Daily Wire", "US", R.drawable.brink_network_the_daily_wire, R.string.brink_network_about_the_daily_wire),
        publisher("Barstool Sports", "US", R.drawable.brink_network_barstool_sports, R.string.brink_network_about_barstool_sports),
        publisher("Ramsey Network", "US", R.drawable.brink_network_ramsey_network, R.string.brink_network_about_ramsey_network),
        publisher("Dear Media", "US", R.drawable.brink_network_dear_media, R.string.brink_network_about_dear_media),
        publisher("Ballen Studios", "US", R.drawable.brink_network_ballen_studios, R.string.brink_network_about_ballen_studios),
        publisher("Team Coco", "US", R.drawable.brink_network_team_coco, R.string.brink_network_about_team_coco, "Team Coco & Earwolf"),
        publisher("Earwolf", "US", R.drawable.brink_network_earwolf, R.string.brink_network_about_earwolf),
        publisher("The Bulwark", "US", R.drawable.brink_network_the_bulwark, R.string.brink_network_about_the_bulwark),
        publisher("SiriusXM", "US", R.drawable.brink_network_siriusxm, R.string.brink_network_about_siriusxm),
        publisher("Sony Music Entertainment", "US", R.drawable.brink_network_sony_music_entertainment, R.string.brink_network_about_sony_music_entertainment),
        publisher("Spotify Studios", "US", R.drawable.brink_network_spotify_studios, R.string.brink_network_about_spotify_studios),
        publisher("Audible Original", "US", R.drawable.brink_network_audible_original, R.string.brink_network_about_audible_original, "Audible Originals"),
        publisher("Acast", "US", R.drawable.brink_network_acast, R.string.brink_network_about_acast),
        publisher("PodcastOne", "US", R.drawable.brink_network_podcastone, R.string.brink_network_about_podcastone),
        publisher("Freakonomics Radio", "US", R.drawable.brink_network_freakonomics_radio, R.string.brink_network_about_freakonomics_radio, "Freakonomics Radio + Stitcher"),
        publisher("Scicomm Media", "US", R.drawable.brink_network_scicomm_media, R.string.brink_network_about_scicomm_media),
        publisher("The Verge", "US", R.drawable.brink_network_the_verge, R.string.brink_network_about_the_verge),
        publisher("New York Magazine", "US", R.drawable.brink_network_new_york_magazine, R.string.brink_network_about_new_york_magazine),
        publisher("Marketplace", "US", R.drawable.brink_network_marketplace, R.string.brink_network_about_marketplace),
        publisher("Andreessen Horowitz", "US", R.drawable.brink_network_andreessen_horowitz, R.string.brink_network_about_andreessen_horowitz),
        publisher("MeidasTouch Network", "US", R.drawable.brink_network_meidastouch_network, R.string.brink_network_about_meidastouch_network),
        publisher("Sportsnet", "CA", R.drawable.brink_network_sportsnet, R.string.brink_network_about_sportsnet),
        publisher("Slumber Studios", "CA", R.drawable.brink_network_slumber_studios, R.string.brink_network_about_slumber_studios),
        publisher("Smosh", "US", R.drawable.brink_network_smosh, R.string.brink_network_about_smosh),
        publisher("The Joe Budden Network", "US", R.drawable.brink_network_the_joe_budden_network, R.string.brink_network_about_the_joe_budden_network),
        publisher("ABC Australia", "AU", R.drawable.brink_network_abc_australia, R.string.brink_network_about_abc_australia),
        publisher("Mamamia Podcasts", "AU", R.drawable.brink_network_mamamia_podcasts, R.string.brink_network_about_mamamia_podcasts),
        publisher("LiSTNR", "AU", R.drawable.brink_network_listnr, R.string.brink_network_about_listnr),
        publisher("Shameless Media", "AU", R.drawable.brink_network_shameless_media, R.string.brink_network_about_shameless_media),
        publisher("The Australian", "AU", R.drawable.brink_network_the_australian, R.string.brink_network_about_the_australian),
        publisher("Brevity Studios", "NZ", R.drawable.brink_network_brevity_studios, R.string.brink_network_about_brevity_studios),
        publisher("RNZ", "NZ", R.drawable.brink_network_rnz, R.string.brink_network_about_rnz),
        publisher("Newstalk ZB", "NZ", R.drawable.brink_network_newstalk_zb, R.string.brink_network_about_newstalk_zb),
        publisher("Radio Hauraki", "NZ", R.drawable.brink_network_radio_hauraki, R.string.brink_network_about_radio_hauraki),
        publisher("ZM Podcast Network", "NZ", R.drawable.brink_network_zm_podcast_network, R.string.brink_network_about_zm_podcast_network),
        publisher("GoLoud", "IE", R.drawable.brink_network_goloud, R.string.brink_network_about_goloud),
        publisher("Irish Independent", "IE", R.drawable.brink_network_irish_independent, R.string.brink_network_about_irish_independent),
        publisher("RTÉ Radio 1", "IE", R.drawable.brink_network_rte_radio_1, R.string.brink_network_about_rte_radio_1),
        publisher("RTÉ Documentary on One", "IE", R.drawable.brink_network_rte_documentary_on_one, R.string.brink_network_about_rte_documentary_on_one),
        publisher("Radio Nova", "FR", R.drawable.brink_network_radio_nova, R.string.brink_network_about_radio_nova),
        publisher("Moneyweb Radio", "ZA", R.drawable.brink_network_moneyweb_radio, R.string.brink_network_about_moneyweb_radio),
        publisher("Mediacorp", "SG", R.drawable.brink_network_mediacorp, R.string.brink_network_about_mediacorp),
        publisher("MOR Entertainment", "PH", R.drawable.brink_network_mor_entertainment, R.string.brink_network_about_mor_entertainment),
        publisher("TBS RADIO", "JP", R.drawable.brink_network_tbs_radio, R.string.brink_network_about_tbs_radio),
        publisher("ニッポン放送", "JP", R.drawable.brink_network_nippon_broadcasting, R.string.brink_network_about_nippon_broadcasting),
        publisher("文化放送PodcastQR", "JP", R.drawable.brink_network_podcast_qr, R.string.brink_network_about_podcast_qr),
        publisher("ラジオ関西", "JP", R.drawable.brink_network_radio_kansai, R.string.brink_network_about_radio_kansai),
        publisher("ラジオNIKKEI", "JP", R.drawable.brink_network_radio_nikkei, R.string.brink_network_about_radio_nikkei),
        publisher("ABCラジオ", "JP", R.drawable.brink_network_abc_radio_japan, R.string.brink_network_about_abc_radio_japan),
        publisher("Sveriges Radio", "SE", R.drawable.brink_network_sveriges_radio, R.string.brink_network_about_sveriges_radio),
        publisher("Perfect Day Media", "SE", R.drawable.brink_network_perfect_day_media, R.string.brink_network_about_perfect_day_media),
        publisher("Podme", "SE", R.drawable.brink_network_podme, R.string.brink_network_about_podme),
        publisher("Expressen", "SE", R.drawable.brink_network_expressen, R.string.brink_network_about_expressen),
        publisher("Podspace", "SE", R.drawable.brink_network_podspace, R.string.brink_network_about_podspace),
        publisher("Podplay", "SE", R.drawable.brink_network_podplay, R.string.brink_network_about_podplay),
        publisher("Aftonbladet Sportbladet", "SE", R.drawable.brink_network_aftonbladet_sportbladet, R.string.brink_network_about_aftonbladet_sportbladet),
        publisher("OnePodcast", "IT", R.drawable.brink_network_onepodcast, R.string.brink_network_about_onepodcast),
        publisher("Radio 24", "IT", R.drawable.brink_network_radio_24, R.string.brink_network_about_radio_24),
        publisher("Radio Deejay", "IT", R.drawable.brink_network_radio_deejay, R.string.brink_network_about_radio_deejay),
        publisher("Chora Media", "IT", R.drawable.brink_network_chora_media, R.string.brink_network_about_chora_media),
        publisher("Il Sole 24 Ore", "IT", R.drawable.brink_network_il_sole_24_ore, R.string.brink_network_about_il_sole_24_ore),
        publisher("Will Media", "IT", R.drawable.brink_network_will_media, R.string.brink_network_about_will_media),
        publisher("La7", "IT", R.drawable.brink_network_la7, R.string.brink_network_about_la7),
        publisher("France Inter", "FR", R.drawable.brink_network_france_inter, R.string.brink_network_about_france_inter),
        publisher("France Culture", "FR", R.drawable.brink_network_france_culture, R.string.brink_network_about_france_culture),
        publisher("France Télévisions", "FR", R.drawable.brink_network_france_televisions, R.string.brink_network_about_france_televisions),
        publisher("Europe 1", "FR", R.drawable.brink_network_europe_1, R.string.brink_network_about_europe_1),
        publisher("RMC", "FR", R.drawable.brink_network_rmc, R.string.brink_network_about_rmc),
        publisher("RTL", "FR", R.drawable.brink_network_rtl, R.string.brink_network_about_rtl),
        publisher("Bababam", "FR", R.drawable.brink_network_bababam, R.string.brink_network_about_bababam),
        publisher("Le Parisien", "FR", R.drawable.brink_network_le_parisien, R.string.brink_network_about_le_parisien),
        publisher("Louie Media", "FR", R.drawable.brink_network_louie_media, R.string.brink_network_about_louie_media),
        publisher("ARTE Radio", "FR", R.drawable.brink_network_arte_radio, R.string.brink_network_about_arte_radio),
        publisher("ARD", "DE", R.drawable.brink_network_ard, R.string.brink_network_about_ard),
        publisher("NDR", "DE", R.drawable.brink_network_ndr, R.string.brink_network_about_ndr),
        publisher("WDR", "DE", R.drawable.brink_network_wdr, R.string.brink_network_about_wdr),
        publisher("Bayerischer Rundfunk", "DE", R.drawable.brink_network_bayerischer_rundfunk, R.string.brink_network_about_bayerischer_rundfunk),
        publisher("WELT", "DE", R.drawable.brink_network_welt, R.string.brink_network_about_welt),
        publisher("tagesschau", "DE", R.drawable.brink_network_tagesschau, R.string.brink_network_about_tagesschau),
        publisher("Deutschlandfunk", "DE", R.drawable.brink_network_deutschlandfunk, R.string.brink_network_about_deutschlandfunk),
        publisher("DIE ZEIT", "DE", R.drawable.brink_network_die_zeit, R.string.brink_network_about_die_zeit),
        publisher("DER SPIEGEL", "DE", R.drawable.brink_network_der_spiegel, R.string.brink_network_about_der_spiegel),
        publisher("Frankfurter Allgemeine Zeitung", "DE", R.drawable.brink_network_frankfurter_allgemeine_zeitung, R.string.brink_network_about_frankfurter_allgemeine_zeitung),
        publisher("BNR Nieuwsradio", "NL", R.drawable.brink_network_bnr_nieuwsradio, R.string.brink_network_about_bnr_nieuwsradio),
        publisher("NRC", "NL", R.drawable.brink_network_nrc, R.string.brink_network_about_nrc),
        publisher("de Volkskrant", "NL", R.drawable.brink_network_de_volkskrant, R.string.brink_network_about_de_volkskrant),
        publisher("De Telegraaf", "NL", R.drawable.brink_network_de_telegraaf, R.string.brink_network_about_de_telegraaf),
        publisher("Voetbal International", "NL", R.drawable.brink_network_voetbal_international, R.string.brink_network_about_voetbal_international),
        publisher("SER Podcast", "ES", R.drawable.brink_network_ser_podcast, R.string.brink_network_about_ser_podcast, "SER"),
        publisher("OndaCero", "ES", R.drawable.brink_network_ondacero, R.string.brink_network_about_ondacero, "Onda Cero"),
        publisher("esRadio", "ES", R.drawable.brink_network_esradio, R.string.brink_network_about_esradio),
        publisher("COPE", "ES", R.drawable.brink_network_cope, R.string.brink_network_about_cope),
        publisher("RAC1", "ES", R.drawable.brink_network_rac1, R.string.brink_network_about_rac1),
        publisher("Podium Podcast", "ES", R.drawable.brink_network_podium_podcast, R.string.brink_network_about_podium_podcast),
        publisher("Radio MARCA", "ES", R.drawable.brink_network_radio_marca, R.string.brink_network_about_radio_marca),
        publisher("Catalunya Ràdio", "ES", R.drawable.brink_network_catalunya_radio, R.string.brink_network_about_catalunya_radio),
        publisher("El Orden Mundial", "ES", R.drawable.brink_network_el_orden_mundial, R.string.brink_network_about_el_orden_mundial),
        publisher("Sonoro", "MX", R.drawable.brink_network_sonoro, R.string.brink_network_about_sonoro),
        publisher("Dudas Media", "MX", R.drawable.brink_network_dudas_media, R.string.brink_network_about_dudas_media),
        publisher("Bloomberg Línea", "MX", R.drawable.brink_network_bloomberg_linea, R.string.brink_network_about_bloomberg_linea),
        publisher("WRadio", "MX", R.drawable.brink_network_wradio, R.string.brink_network_about_wradio),
        publisher("Radio Fórmula", "MX", R.drawable.brink_network_radio_formula, R.string.brink_network_about_radio_formula),
        publisher("CBN", "BR", R.drawable.brink_network_cbn, R.string.brink_network_about_cbn),
        publisher("Jovem Nerd", "BR", R.drawable.brink_network_jovem_nerd, R.string.brink_network_about_jovem_nerd),
        publisher("UOL", "BR", R.drawable.brink_network_uol, R.string.brink_network_about_uol),
        publisher("G1", "BR", R.drawable.brink_network_g1, R.string.brink_network_about_g1),
        publisher("Central 3 Podcasts", "BR", R.drawable.brink_network_central_3_podcasts, R.string.brink_network_about_central_3_podcasts),
        publisher("Grupo Primo", "BR", R.drawable.brink_network_grupo_primo, R.string.brink_network_about_grupo_primo),
        publisher("B9", "BR", R.drawable.brink_network_b9, R.string.brink_network_about_b9),
    )
    val all = featured + directory
    private val byArtist = buildMap {
        for (network in directory) for (alias in network.aliases) put(alias, network)
    }

    fun network(id: String?): BrinkPodcastNetwork? = all.firstOrNull { it.id == id }

    /** Networks with a show in [shows], in catalogue order, with their counts: the Search Shows filter's pills. */
    fun facets(shows: List<Show>): List<Pair<BrinkPodcastNetwork, Int>> {
        if (shows.isEmpty()) return emptyList()
        val counts = HashMap<String, Int>()
        for (show in shows) {
            val author = BrinkPodcastNetwork.normalize(show.publisher)
            if (author.isEmpty()) continue
            byArtist[author]?.let { counts[it.id] = (counts[it.id] ?: 0) + 1 }
            for (network in featured) if (network.matchesNormalized(author)) counts[network.id] = (counts[network.id] ?: 0) + 1
        }
        return all.mapNotNull { network -> counts[network.id]?.let { network to it } }
    }

    /** [shows] narrowed to one network, order kept. A null or unknown id is "All networks". */
    fun filter(shows: List<Show>, networkId: String?): List<Show> {
        val network = network(networkId) ?: return shows
        return shows.filter { network.matches(it.publisher) }
    }

    /** The network's shows from a directory search, alias-filtered, pinned hero first (iPhone `fetchPodcastsForNetwork`). */
    fun shelf(network: BrinkPodcastNetwork, results: List<Pair<Long, Show>>, limit: Int = SHELF_LIMIT): List<Show> {
        val seen = HashSet<Long>()
        val seenShows = HashSet<String>()
        val picked = ArrayList<Pair<Long, Show>>()
        for ((id, show) in results) {
            if (!network.matches(show.publisher)) continue
            if (id > 0 && !seen.add(id)) continue
            if (!seenShows.add(show.id)) continue
            picked += id to show
            if (picked.size >= limit) break
        }
        val pinned = network.pinnedCollectionId?.let { id -> picked.indexOfFirst { it.first == id } } ?: -1
        if (pinned > 0) picked.add(0, picked.removeAt(pinned))
        return picked.map { it.second }
    }

    /** Count each genre once per show, even when the primary category is repeated. */
    fun topGenres(shows: List<Show>): List<String> {
        val labels = linkedMapOf<String, String>()
        val counts = mutableMapOf<String, Int>()
        for (show in shows) {
            val seen = mutableSetOf<String>()
            for (raw in show.genres + show.category) {
                val label = BrinkShowGenres.label(raw) ?: continue
                val key = label.lowercase(Locale.ROOT)
                if (!seen.add(key)) continue
                labels.putIfAbsent(key, label)
                counts[key] = (counts[key] ?: 0) + 1
            }
        }
        return labels.keys.sortedByDescending { counts[it] }.take(6).map(labels::getValue)
    }

    // Apple search is storefront-specific. Always include international results alongside the local storefront.
    fun markets(network: BrinkPodcastNetwork, region: String): List<String> =
        listOf(network.primaryMarket, "US", "GB", region.uppercase(Locale.ROOT)).filter { it.isNotBlank() }.distinct()

    const val SHELF_LIMIT = 54
}

/**
 * Discover rails that iPhone loads for itself: trending episodes (Brink's own score over Apple's chart, as
 * `RegionTrendingEpisodesService`), publisher networks and Editor's Choice. Each result is held in a
 * small, bounded in-memory cache with iPhone's refresh intervals; rows are directory headers, never feeds.
 */
internal object BrinkDiscoverData {
    private const val EDITORS_CHOICE = "https://trybrink.app/api/editors-choice"
    private const val TRENDING_TTL = 30 * 60_000L
    private const val NETWORKS_TTL = 60 * 60_000L
    private const val EDITORS_TTL = 15 * 60_000L
    const val TRENDING_SEEDS = 12
    const val TRENDING_SEEDS_CONSTRAINED = 6
    const val TRENDING_RESULTS = 10
    const val TRENDING_MAX_DAYS = 21
    private const val MAX_KEYS = 6

    val trending = mutableStateMapOf<String, BrinkDiscoverRail<BrinkRemoteEpisode>>()
    private val networks = mutableStateMapOf<String, BrinkDiscoverRail<Show>>()
    val editorsChoice = mutableStateMapOf<String, BrinkDiscoverRail<Show>>()
    private val loadedAt = HashMap<String, Long>()
    private val requests = Semaphore(3)

    fun trendingKey(region: String, genre: Int?, home: Boolean = false) = (if (home) "home:" else "") + "$region:${genre ?: "all"}"

    private fun fresh(key: String, ttl: Long) = loadedAt[key]?.let { System.currentTimeMillis() - it < ttl } == true

    private fun <T> trim(map: MutableMap<String, T>) {
        while (map.size > MAX_KEYS) {
            val oldest = map.keys.minByOrNull { loadedAt[it] ?: 0L } ?: return
            map.remove(oldest); loadedAt.remove(oldest)
        }
    }

    /** Called on the main thread; network and parsing run on IO. A failed refresh keeps the rows it had. */
    private suspend fun <T> load(map: MutableMap<String, BrinkDiscoverRail<T>>, key: String, ttl: Long, force: Boolean,
        fetch: suspend () -> List<T>) {
        val previous = map[key]
        if (!force && previous != null && !previous.loading && fresh(key, ttl)) return
        map[key] = BrinkDiscoverRail(previous?.rows.orEmpty(), loading = true)
        val rows = try { withContext(Dispatchers.IO) { fetch() } }
            catch (cancelled: CancellationException) { map[key] = BrinkDiscoverRail(previous?.rows.orEmpty()); throw cancelled }
            catch (_: Exception) { null }
        if (rows.isNullOrEmpty()) {
            map[key] = BrinkDiscoverRail(previous?.rows.orEmpty(), failed = rows == null && previous?.rows.isNullOrEmpty())
            if (rows != null) loadedAt["$key"] = System.currentTimeMillis()
        } else {
            map[key] = BrinkDiscoverRail(rows)
            loadedAt[key] = System.currentTimeMillis()
        }
        trim(map)
    }

    // region Trending episodes

    /**
     * Each chart show's newest episode from Apple's episode index, scored `1/√rank × (1 − days/21)`: rank dominates
     * with diminishing returns, and a fresh episode from #25 can outrank a two-week-old one from #1. Older than 21
     * days is left out. iPhone also reads a missing show's feed; Brink skips that so the rail never downloads feeds.
     */
    suspend fun loadTrending(region: String, genre: Int?, chart: List<BrinkRankedShow>, constrained: Boolean, force: Boolean = false, home: Boolean = false) {
        if (chart.isEmpty()) return
        load(trending, trendingKey(region, genre, home), TRENDING_TTL, force) {
            trendingEpisodes(chart, constrained, System.currentTimeMillis()) { seed ->
                val id = seed.id.removePrefix("itunes-").toLongOrNull() ?: return@trendingEpisodes null
                requests.withPermit { latestEpisodes(id, seed, region).maxByOrNull { it.publishedAt } }
            }
        }
    }

    internal suspend fun trendingEpisodes(chart: List<BrinkRankedShow>, constrained: Boolean, now: Long,
        newest: suspend (Show) -> BrinkRemoteEpisode?): List<BrinkRemoteEpisode> {
        val batchSize = if (constrained) TRENDING_SEEDS_CONSTRAINED else TRENDING_SEEDS
        val seeds = chart.sortedBy { it.rank }.distinctBy { it.show.id }.take(batchSize * 2)
        val collected = mutableListOf<Pair<Int, BrinkRemoteEpisode>>()
        var ranked = emptyList<BrinkRemoteEpisode>()
        // Only look past the first batch for missing slots. Keep the same concurrency cap on both passes.
        for (batch in seeds.chunked(batchSize)) {
            val results = coroutineScope {
                batch.map { seed ->
                    async {
                        try { seed.rank to newest(seed.show) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                }.awaitAll().filterNotNull()
            }
            // An outage should keep cached episodes and allow a retry, not cache an empty list.
            if (results.isEmpty()) {
                if (ranked.isEmpty()) error("Trending episode lookups failed")
                break
            }
            results.forEach { (rank, row) -> if (row != null) collected.add(rank to row) }
            ranked = score(collected, now)
            if (ranked.size >= TRENDING_RESULTS) break
        }
        return ranked
    }

    internal fun score(collected: List<Pair<Int, BrinkRemoteEpisode>>, now: Long): List<BrinkRemoteEpisode> {
        val cutoff = now - TRENDING_MAX_DAYS * 86_400_000L
        val seen = HashSet<String>()
        return collected.sortedBy { it.first }.mapNotNull { (rank, episode) ->
            if (episode.publishedAt < cutoff || episode.audio.isBlank() && episode.guid.isBlank()) return@mapNotNull null
            if (!seen.add(episode.audio.ifBlank { episode.feedUrl + "|" + episode.guid }.lowercase(Locale.ROOT))) return@mapNotNull null
            val days = maxOf(0.0, (now - episode.publishedAt) / 86_400_000.0)
            val score = (1.0 / sqrt(rank.toDouble())) * maxOf(0.0, 1.0 - days / TRENDING_MAX_DAYS)
            Triple(episode, rank, score)
        }.sortedWith(compareByDescending<Triple<BrinkRemoteEpisode, Int, Double>> { it.third }.thenBy { it.second })
            .take(TRENDING_RESULTS).map { it.first }
    }

    private fun latestEpisodes(collectionId: Long, seed: Show, region: String): List<BrinkRemoteEpisode> {
        val json = JSONObject(get("https://itunes.apple.com/lookup?id=$collectionId&entity=podcastEpisode&limit=3&country=$region"))
        // Episode rows usually carry the feed; the chart's header fills it in when they don't.
        json.optJSONArray("results")?.let { rows ->
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                if (row.optString("feedUrl").isBlank() && seed.feedUrl.startsWith("https://")) row.put("feedUrl", seed.feedUrl)
                if (row.optString("collectionName").isBlank()) row.put("collectionName", seed.title)
                if (row.optString("artworkUrl600").isBlank() && seed.artworkUrl.isNotBlank()) row.put("artworkUrl600", seed.artworkUrl)
            }
        }
        return BrinkRemoteEpisodes.parse(json.toString())
    }

    // endregion
    // region Networks

    private fun networkKey(region: String, network: BrinkPodcastNetwork) = "network:$region:${network.id}"

    fun networkShows(region: String, network: BrinkPodcastNetwork) = networks[networkKey(region, network)]

    suspend fun loadNetwork(region: String, network: BrinkPodcastNetwork, force: Boolean = false) =
        load(networks, networkKey(region, network), NETWORKS_TTL, force) {
            val results = coroutineScope {
                BrinkPodcastNetworks.markets(network, region).map { market ->
                    async {
                        try {
                            requests.withPermit {
                                directorySearch(network.searchTerm, market, BrinkPodcastNetworks.SHELF_LIMIT)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                }.awaitAll()
            }
            // Keep partial results when a storefront fails, but allow retry if nothing matched.
            val matches = results.filterNotNull().flatten()
            val shows = BrinkPodcastNetworks.shelf(network, matches, limit = matches.size)
            if (shows.isEmpty() && results.any { it == null }) error("Network search unavailable")
            shows
        }

    private fun directorySearch(term: String, region: String, limit: Int): List<Pair<Long, Show>> {
        val rows = JSONObject(get("https://itunes.apple.com/search?term=${URLEncoder.encode(term, "UTF-8")}&media=podcast&entity=podcast" +
            "&limit=$limit&country=$region")).optJSONArray("results") ?: JSONArray()
        return (0 until minOf(rows.length(), limit)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optLong("collectionId")
            directoryShow(id, row.optString("collectionName"), row.optString("artistName"), row.optString("primaryGenreName"),
                row.optString("feedUrl"), row.optString("artworkUrl600").ifBlank { row.optString("artworkUrl100") },
                BrinkShowGenres.fromJson(row.optJSONArray("genres")))?.let { id to it }
        }
    }

    // endregion
    // region Editor's Choice

    suspend fun loadEditorsChoice(force: Boolean = false) = load(editorsChoice, "all", EDITORS_TTL, force) {
        val rows = JSONObject(get(EDITORS_CHOICE)).optJSONArray("podcasts") ?: JSONArray()
        val picked = (0 until minOf(rows.length(), 40)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val show = directoryShow(row.optLong("id"), row.optString("name"), row.optString("artistName"),
                row.optJSONArray("genres")?.optString(0).orEmpty(), row.optString("feedUrl"), row.optString("artworkUrl"),
                BrinkShowGenres.fromJson(row.optJSONArray("genres"))) ?: return@mapNotNull null
            show to row.optBoolean("isHero")
        }.distinctBy { BrinkFeedIdentity.key(it.first.feedUrl) ?: it.first.feedUrl }
        // The hero leads; the rest keep the editors' order.
        picked.sortedBy { if (it.second) 0 else 1 }.map { it.first }
    }

    // endregion

    /** A directory header like Brink's chart rows: `itunes-<id>` when Apple's ID is known, otherwise keyed by feed. */
    internal fun directoryShow(collectionId: Long, title: String, artist: String, genre: String, feed: String, artwork: String,
        genres: List<String>): Show? {
        val feedUrl = feed.trim().takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: return null
        if (!BrinkLinkedPrivacy.canShareFeed(feedUrl)) return null
        val name = title.trim().take(300).ifBlank { return null }
        val id = if (collectionId > 0) "itunes-$collectionId" else "directory-" + BrinkFeedParser.stableId(feedUrl)
        return Show(id, name, artist.trim().take(300), genre.ifBlank { "Podcast" }, "", R.drawable.brink_podcast_placeholder,
            emptyList(), feedUrl, artwork.trim().takeIf { it.startsWith("https://") }.orEmpty(), genres = genres)
    }

    private fun get(url: String, limit: Int = 512 * 1024): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000; connection.readTimeout = 12_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "Brink-Android/1.0")
            check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            return connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    check(out.size() <= limit) { "Response too large" }
                }
                out.toString(Charsets.UTF_8.name())
            }
        } finally { connection.disconnect() }
    }
}
