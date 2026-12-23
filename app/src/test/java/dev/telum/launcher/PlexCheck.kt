package dev.telum.launcher

/** What Telum makes of Plex's replies, and the row Home gets from them. Titles and ids are invented. */
fun main() {
    // Linking: no token until the user has entered the code.
    val pin = PlexApi.pin("""{"id":41,"code":"AB3D","expiresIn":899,"authToken":null}""")
    check(pin.id == 41L && pin.code == "AB3D" && pin.expiresInSeconds == 899L)
    check(PlexApi.pinToken("""{"id":41,"code":"AB3D","authToken":null}""") == null)
    check(PlexApi.pinToken("""{"id":41,"code":"AB3D","authToken":"account-token"}""") == "account-token")

    // Servers: only real servers with a token and a direct https address, home network first.
    val servers = PlexApi.servers("""[
        {"provides":"client,server","clientIdentifier":"attic","accessToken":"attic-token","connections":[
            {"uri":"https://attic.example:32400/","local":false,"relay":false},
            {"uri":"https://relay.example:8443","local":false,"relay":true},
            {"uri":"http://10.0.0.5:32400","local":true,"relay":false},
            {"uri":"https://10-0-0-5.example:32400","local":true,"relay":false}]},
        {"provides":"client,player,pubsub-player","clientIdentifier":"tv","accessToken":"t","connections":[{"uri":"https://tv.example","local":true}]},
        {"provides":"media-server-companion","clientIdentifier":"companion","accessToken":"t","connections":[{"uri":"https://companion.example","local":true}]},
        {"provides":"server","clientIdentifier":"insecure","accessToken":"t","connections":[{"uri":"http://10.0.0.6:32400","local":true}]},
        {"provides":"server","clientIdentifier":"relayed","accessToken":"t","connections":[{"uri":"https://relay.example","relay":true}]},
        {"provides":"server","clientIdentifier":"no-token","accessToken":null,"connections":[{"uri":"https://no-token.example","local":true}]}
    ]""")
    check(servers.map { it.id } == listOf("attic")) { servers.map { it.id } }
    check(servers[0].token == "attic-token")
    check(servers[0].addresses == listOf("https://10-0-0-5.example:32400", "https://attic.example:32400"))

    // The row: continue and on-deck hubs only, films and episodes only, each once, in the server's order.
    val home = "https://10-0-0-5.example:32400"
    val attic = PlexApi.continueWatching("""{"MediaContainer":{"Hub":[
        {"hubIdentifier":"home.continue","Metadata":[
            {"type":"episode","ratingKey":"12","title":"Low Tide","grandparentTitle":"Harbour Lights","parentIndex":2,"index":5,
             "thumb":"/library/metadata/12/thumb/1","parentThumb":"/library/metadata/11/thumb/1","grandparentThumb":"/library/metadata/10/thumb/1",
             "duration":2700000},
            {"type":"movie","ratingKey":"30","title":"The Paper Comet","thumb":"https://images.example/comet.jpg",
             "viewOffset":754321,"duration":6000000,"lastViewedAt":1000},
            {"type":"track","ratingKey":"40","title":"A Song"},
            {"type":"movie","title":"No Key"}]},
        {"hubIdentifier":"home.ondeck","Metadata":[
            {"type":"movie","ratingKey":"30","title":"The Paper Comet"},
            {"type":"movie","ratingKey":"31","title":"Plain Poster","thumb":"http://images.example/plain.jpg","lastViewedAt":500}]},
        {"hubIdentifier":"home.movies.recent","Metadata":[{"type":"movie","ratingKey":"99","title":"Just Added"}]},
        {"hubIdentifier":"home.playlists"}
    ]}}""", "attic", home)
    check(attic.map { it.programme.key } == listOf("plex:attic:12", "plex:attic:30", "plex:attic:31"))
    check(PlexApi.continueWatching("""{"MediaContainer":{"size":0}}""", "attic", home).isEmpty())

    val (episode, film, plain) = attic.map { it.programme }
    check(episode.title == "Harbour Lights" && episode.detail == "S2 E5 · Low Tide") { episode.detail }
    check(episode.position == 0L && episode.duration == 2_700_000L && episode.portrait)
    check(film.title == "The Paper Comet" && film.detail == "" && film.position == 754_321L && film.portrait)

    // The show's poster at its server; an outside https image as it is; never plain http.
    check(episode.art == "$home/photo/:/transcode?width=280&height=420&minSize=1&upscale=1&format=jpeg" +
        "&url=%2Flibrary%2Fmetadata%2F10%2Fthumb%2F1") { episode.art.toString() }
    check(film.art == "https://images.example/comet.jpg")
    check(plain.art == null)

    // Opens that film in the Plex app, where the user left it.
    check(film.intent == "plex://watch/video?uri=server%3A%2F%2Fattic%2Fcom.plexapp.plugins.library%2Flibrary%2Fmetadata%2F30&offset=754")
    check(episode.intent!!.endsWith("%2F12&offset=0"))

    // One server keeps its order. Several go by last watched, and a next episode stays above the item it was above.
    val cabin = PlexApi.continueWatching("""{"MediaContainer":{"Hub":[{"hubIdentifier":"home.continue","Metadata":[
        {"type":"movie","ratingKey":"1","title":"Older First","lastViewedAt":700},
        {"type":"movie","ratingKey":"2","title":"Newer Second","lastViewedAt":2000}]}]}}""", "cabin", "https://cabin.example")
    check(PlexApi.mergeRows(listOf(cabin, emptyList())).map { it.title } == listOf("Older First", "Newer Second"))
    check(PlexApi.mergeRows(listOf(attic, cabin)).map { it.title } ==
        listOf("Newer Second", "Harbour Lights", "The Paper Comet", "Older First", "Plain Poster"))
    check(PlexApi.mergeRows(emptyList()).isEmpty())

    // Home: Plex's own row comes first and replaces one of the same name; other rows and apps stay.
    val recommended = Shelf(PLEX_APP, "Recommended", listOf(plain))
    val published = mapOf(
        PLEX_APP to listOf(recommended, Shelf(PLEX_APP, "Continue watching", listOf(film))),
        "app.example" to listOf(Shelf("app.example", "History", listOf(plain))),
    )
    val merged = withPlex(published, listOf(episode))
    check(merged.getValue(PLEX_APP).map { it.name } == listOf("Continue watching", "Recommended"))
    check(merged.getValue(PLEX_APP)[0].items == listOf(episode))
    check(merged["app.example"] == published["app.example"])
    // Only a next episode is left: it is still what the user is watching, so Automatic shows it.
    check(merged.getValue(PLEX_APP).first { it.progress }.items == listOf(episode))
    check(withPlex(emptyMap(), listOf(film)).keys == setOf(PLEX_APP))
    check(withPlex(published, emptyList()) == published)
    println("Plex checks passed: link, servers, row, artwork, launch link and merging.")
}
