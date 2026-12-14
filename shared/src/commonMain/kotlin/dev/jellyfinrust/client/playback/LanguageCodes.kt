package dev.jellyfinrust.client.playback

/**
 * Language codes as comparable keys. The server reports ISO 639-2 codes (B or T: "ger", "deu"),
 * mpv reports what the file says, and Media3 normalizes them to ISO 639-1 with a macrolanguage
 * prefix where it must ("slv" becomes "sl", "nob" "no-nob", "ind" "ms-ind"). Each is reduced to
 * the ISO 639-1 code (or, for a language without one, the 639-2 code).
 */
private const val ISO_639_PAIRS = """
        aa:aar ab:abk ae:ave af:afr ak:aka am:amh an:arg ar:ara
        as:asm av:ava ay:aym az:aze ba:bak be:bel bg:bul bh:bih
        bi:bis bm:bam bn:ben bo:bod br:bre bs:bos ca:cat ce:che
        ch:cha co:cos cr:cre cs:ces cu:chu cv:chv cy:cym da:dan
        de:deu dv:div dz:dzo ee:ewe el:ell en:eng eo:epo es:spa
        et:est eu:eus fa:fas ff:ful fi:fin fj:fij fo:fao fr:fra
        fy:fry ga:gle gd:gla gl:glg gn:grn gu:guj gv:glv ha:hau
        he:heb hi:hin ho:hmo hr:hrv ht:hat hu:hun hy:hye hz:her
        ia:ina id:ind ie:ile ig:ibo ii:iii ik:ipk io:ido is:isl
        it:ita iu:iku ja:jpn jv:jav ka:kat kg:kon ki:kik kj:kua
        kk:kaz kl:kal km:khm kn:kan ko:kor kr:kau ks:kas ku:kur
        kv:kom kw:cor ky:kir la:lat lb:ltz lg:lug li:lim ln:lin
        lo:lao lt:lit lu:lub lv:lav mg:mlg mh:mah mi:mri mk:mkd
        ml:mal mn:mon mr:mar ms:msa mt:mlt my:mya na:nau nb:nob
        nd:nde ne:nep ng:ndo nl:nld nn:nno no:nor nr:nbl nv:nav
        ny:nya oc:oci oj:oji om:orm or:ori os:oss pa:pan pi:pli
        pl:pol ps:pus pt:por qu:que rm:roh rn:run ro:ron ru:rus
        rw:kin sa:san sc:srd sd:snd se:sme sg:sag si:sin sk:slk
        sl:slv sm:smo sn:sna so:som sq:sqi sr:srp ss:ssw st:sot
        su:sun sv:swe sw:swa ta:tam te:tel tg:tgk th:tha ti:tir
        tk:tuk tl:tgl tn:tsn to:ton tr:tur ts:tso tt:tat tw:twi
        ty:tah ug:uig uk:ukr ur:urd uz:uzb ve:ven vi:vie vo:vol
        wa:wln wo:wol xh:xho yi:yid yo:yor za:zha zh:zho zu:zul
"""

/** ISO 639-2 bibliographic codes that differ from the terminologic ones in [ISO_639_PAIRS]. */
private const val BIBLIOGRAPHIC = "alb:sq arm:hy baq:eu bur:my chi:zh cze:cs dut:nl fre:fr geo:ka ger:de gre:el ice:is mac:mk mao:mi may:ms per:fa rum:ro slo:sk tib:bo wel:cy"

/** Retired and informal codes still in use ("in" and "iw" are what Android's Locale says), and "fil", Filipino. */
private const val ALIASES = "in:id iw:he ji:yi mo:ro fil:tl"

private val TO_ISO_639_1: Map<String, String> = buildMap {
    for (pair in ISO_639_PAIRS.split(' ', '\n').filter { it.isNotBlank() }) {
        val (two, three) = pair.split(':')
        put(two, two)
        put(three, two)
    }
    for (pair in (BIBLIOGRAPHIC + " " + ALIASES).split(' ')) {
        val (from, to) = pair.split(':')
        put(from, to)
    }
}

/**
 * The keys a language code stands for: empty for none or "und". Media3's "no-nob" is both Norwegian
 * and Bokmal, so two codes are the same language when their keys share one.
 */
fun languageKeys(code: String?): Set<String> {
    val parts = code?.trim()?.lowercase()?.split('-', '_').orEmpty().filter { it.isNotEmpty() }
    if (parts.isEmpty() || parts[0] == "und") return emptySet()
    val keys = mutableSetOf<String>()
    keys += TO_ISO_639_1[parts[0]] ?: parts[0]
    // "no-nob", "ms-ind": the last part names the individual language. Longer ones are scripts or regions.
    parts.drop(1).lastOrNull()?.takeIf { it.length == 3 }?.let { keys += TO_ISO_639_1[it] ?: it }
    return keys
}
