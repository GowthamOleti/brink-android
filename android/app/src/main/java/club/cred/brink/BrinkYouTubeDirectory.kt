package club.cred.brink

/** Public editorial links shared with the iOS discovery directory. */
internal object BrinkYouTubeDirectory {
    data class Channel(val sourceId: String, val name: String, val aliases: List<String>) {
        val webUrl: String get() = BrinkYouTubeCatalog.sourceUrl(sourceId)
        val searchText: String = BrinkSearchPolicy.normalizedText((listOf(name) + aliases).joinToString(" "))
    }

    private val channels = listOf(
        Channel("UCEcrRXW3oEYfUctetZTAWLw", "WVFRM Podcast", listOf("waveform", "wvfrm podcast", "waveform the mkbhd podcast")),
        Channel("PL39u5ZEfYDEO5PaNRWyqloGY6zzJ1fjBa", "The Verge", listOf("the vergecast", "vergecast")),
        Channel("UCzQUP1qoWDoEbmsQxvdjxgQ", "PowerfulJRE", listOf("the joe rogan experience", "joe rogan experience", "jre")),
        Channel("UCSHZKyawb77ixDdsGog4iWA", "Lex Fridman", listOf("lex fridman podcast")),
        Channel("UC2D2CMWXMOVWx7giW1n3LIg", "Huberman Lab", listOf("huberman lab")),
        Channel("UCGq-a57w-aPwyi3pW7XLiHw", "The Diary Of A CEO", listOf("the diary of a ceo with steven bartlett", "the diary of a ceo")),
        Channel("UC5AQEUAwCh1sGDvkQtkDWUQ", "Theo Von", listOf("this past weekend w theo von", "this past weekend")),
        Channel("UCVRm2Ho8cL3lvWDyp2ayuFw", "New Heights", listOf("new heights with jason and travis kelce", "new heights with jason travis kelce", "new heights")),
        Channel("UCESLZhusAkFfsNsApnjF_Cg", "All-In Podcast", listOf("all in with chamath jason sacks friedberg", "all in podcast")),
        Channel("UC6t1O76G0jYXOAoYCm153dA", "Lenny's Podcast", listOf("lenny s podcast", "lennys podcast")),
        Channel("UCzwCEE_PchiBULMnAJqhGVg", "Raj Shamani", listOf("figuring out with raj shamani", "figuring out")),
        Channel("UCyaN6mg5u8Cjy2ZI4ikWaug", "My First Million", listOf("my first million")),
        Channel("UCIaH-gZIVC432YRjNVvnyCA", "Chris Williamson", listOf("modern wisdom", "modern wisdom with chris williamson")),
        Channel("UC5PstSsGrRwj2o6asQpC4Rg", "FLAGRANT", listOf("flagrant", "andrew schulz s flagrant with akaash singh", "andrew schulz's flagrant with akaash singh")),
        Channel("UCGeBogGDZ9W3dsGx-mWQGJA", "IMPAULSIVE", listOf("impaulsive with logan paul", "impaulsive")),
        Channel("UCGX7nGXpz-CmO_Arg-cgJ7A", "PBD Podcast", listOf("pbd podcast")),
        Channel("UCkoujZQZatbqy4KGcgjpVxQ", "Shawn Ryan Show", listOf("shawn ryan show", "the shawn ryan show")),
        Channel("UCbk_QsfaFZG6PdQeCvaYXJQ", "Jay Shetty Podcast", listOf("on purpose with jay shetty", "on purpose")),
        Channel("UCPxMZIFE856tbTfdkdjzTSQ", "BeerBiceps", listOf("the ranveer show", "the ranveer show हिंदी", "trs हिंदी")),
        Channel("UCnC8SAZzQiBGYVSKZ_S3y4Q", "Nikhil Kamath", listOf("wtf is with nikhil kamath", "people by wtf")),
        Channel("UCpxeZOtkfaucYSjyrDfQLEA", "The School of Greatness", listOf("the school of greatness", "the school of greatness with lewis howes")),
        Channel("UCznv7Vf9nBdJYvBagFdAHWw", "Tim Ferriss", listOf("the tim ferriss show", "tim ferriss show")),
        Channel("UCXl4i9dYBrFOabk0xGmbkRA", "Dwarkesh Patel", listOf("dwarkesh podcast", "the dwarkesh podcast")),
        Channel("UCMSYZVlQmyG8_2MkIKzg0kw", "The Iced Coffee Hour", listOf("the iced coffee hour", "iced coffee hour")),
        Channel("UCamLstJyCa-t5gfZegxsFMw", "Colin and Samir", listOf("the colin and samir show", "colin and samir show")),
        Channel("UCyFqFYfTW2VoIQKylJ04Rtw", "Acquired", listOf("acquired", "acquired podcast")),
    )
    private val providerWords = setOf("youtube", "yt", "video", "videos", "podcast", "podcasts")

    fun matching(query: String): List<Channel> {
        val words = BrinkSearchPolicy.normalizedText(query).split(' ').filter(String::isNotEmpty)
        val tokens = words.filterNot(providerWords::contains)
        if (tokens.isEmpty() && words.isNotEmpty() && words.none { it in setOf("youtube", "yt", "video", "videos") }) return emptyList()
        return channels.filter { channel -> tokens.all(channel.searchText::contains) }
    }
}
