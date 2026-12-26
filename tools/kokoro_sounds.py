"""English dictionaries in Kokoro's sound alphabet, with the relaxed, everyday sounds its voices were trained on."""
import re

PHONES = dict(
    AA="ɑ", AE="æ", AH="ʌ", AO="ɔ", AW="W", AY="I", B="b", CH="ʧ", D="d",
    DH="ð", EH="ɛ", ER="ɜɹ", EY="A", F="f", G="ɡ", HH="h", IH="ɪ",
    IY="i", JH="ʤ", K="k", L="l", M="m", N="n", NG="ŋ", OW="O", OY="Y",
    P="p", R="ɹ", S="s", SH="ʃ", T="t", TH="θ", UH="ʊ", UW="u", V="v",
    W="w", Y="j", Z="z", ZH="ʒ",
)

# MFA's allophones are projected onto the Kokoro British phone inventory.
UK_VOWELS = {
    "a": "a", "aj": "I", "aw": "W", "e": "ɛ", "ej": "A", "i": "i", "iː": "iː",
    "ɐ": "ʌ", "ɑ": "ɑ", "ɑː": "ɑː", "ɒ": "ɒ", "ɒː": "ɔː", "ɔj": "Y",
    "ə": "ə", "əw": "Q", "ɛ": "ɛ", "ɛː": "ɛː", "ɜ": "ɜ", "ɜː": "ɜː",
    "ɪ": "ɪ", "ʉ": "u", "ʉː": "uː", "ʊ": "ʊ",
}
UK_CONSONANTS = {
    **{phone: phone for phone in "bdfhjklmnpstvwzðŋɡɹʃʒθ"},
    "cʷ": "kw", "dʒ": "ʤ", "d̪": "ð", "kʰ": "k", "kʷ": "kw", "m̩": "ᵊm", "n̩": "ᵊn",
    "pʰ": "p", "pʷ": "pw", "tʃ": "ʧ", "tʰ": "t", "tʷ": "tw", "t̪": "θ", "vʷ": "vw",
    "ɟʷ": "ɡw", "ɡʷ": "ɡw", "ɫ": "l", "ɫ̩": "ᵊl", "ʔ": "t",
}
# Consonants softened by the next sound. Only before these vowels is there a real y, as in "beauty" but not "bee".
UK_SOFT = {
    "bʲ": "b", "c": "k", "cʰ": "k", "dʲ": "d", "fʲ": "f", "mʲ": "m", "pʲ": "p", "tʲ": "t", "vʲ": "v",
    "ç": "h", "ɟ": "ɡ", "ɲ": "n", "ʎ": "l",
}
UK_GLIDES = {"ʉ", "ʉː", "ʊ", "ə", "ɒː"}
US_VOWELS = "ɑæʌɔWIɛɜAɪiOYʊuə"
VOWELS = US_VOWELS + "ᵊᵻɐ"
STRESSES = "ˈˌ"
SIBILANTS = "szʃʒʧʤ"
CONSONANTS = f"[^{US_VOWELS}{STRESSES}]"


def phonemes(arpabet):
    for phone in arpabet.split():
        stress = phone[-1] if phone[-1].isdigit() else ""
        if stress in ("1", "2"):
            yield "ˈ" if stress == "1" else "ˌ"
        yield {"AH0": "ə", "ER0": "əɹ"}.get(phone) or PHONES[phone.rstrip("012")]


def half(phones):
    return phones.replace("ˌ", "").replace("ˈ", "ˌ")


def relaxed(phones):
    return phones.replace("ˈ", "").replace("ˌ", "")


def stressed(phones):
    """Some entries of the larger word list have no main stress, or two."""
    if "ˈ" in phones:
        first = phones.index("ˈ") + 1
        return phones[:first] + phones[first:].replace("ˈ", "ˌ")
    if "ˌ" in phones:
        return phones.replace("ˌ", "ˈ", 1)
    vowels = [index for index, phone in enumerate(phones) if phone in US_VOWELS]
    if not vowels:
        return phones
    at = next((index for index in vowels if phones[index] != "ə"), vowels[0])
    return phones[:at] + "ˈ" + phones[at:]


def everyday(word, phones):
    """American speech as people say it: the quick t of "city", the swallowed vowel of "little" and "season"."""
    said = ""
    for index, phone in enumerate(phones):
        before = phones[index - 1] if index else ""
        after = phones[index + 1:index + 2]
        beyond = phones[index + 2:index + 3]
        closed = not beyond or beyond not in VOWELS + STRESSES
        if phone == "t" and before and before in VOWELS + "ɹ" and after and after in "əɪiOu" and (after, beyond) != ("ə", "n"):
            said += "T"
        elif phone == "ə" and after == "l" and closed and before and before not in VOWELS + STRESSES + "ɹwj":
            said += "ᵊ"
        elif phone == "ə" and after == "n" and closed and before and before in "tdsz":
            # "Certain" and "written" lose the vowel altogether.
            said += "" if before == "t" and phones[max(0, index - 2):index - 1] in VOWELS + "ɹ" else "ᵊ"
        else:
            said += phone
    return endings(word, beginnings(word, said)).replace("ˈiɹ", "ˈɪɹ").replace("ˌiɹ", "ˌɪɹ")


def swallowed(phones):
    """The British vowel of "little" and "season"."""
    return re.sub("(?<=[bdfkpstvzθʃʒʧʤɡ])ə(?=l(?:[^ˈˌaɑɒɔəɛɜɪiʊuʌAIOQWY]|$))|(?<=[dsvz])ə(?=n(?:[^ˈˌaɑɒɔəɛɜɪiʊuʌAIOQWY]|$))", "ᵊ", phones)


def beginnings(word, phones):
    if re.match("be|de|re|di", word):
        phones = re.sub(f"^([bdɹ])ˌ?[ɪi](?={CONSONANTS}+[ˈˌ])", r"\1ə", phones)
    if re.match("un|up", word):
        phones = re.sub("^ə", "ˌʌ", phones)
    if re.match("en|em|ex", word):
        phones = re.sub(f"^ɛ(?={CONSONANTS}+[ˈˌ])", "ɪ", phones)
    if re.match("in|im", word):
        phones = re.sub(f"^ˌɪ(?=[nm]{CONSONANTS}*ˈ)", "ɪ", phones)
    return phones


def endings(word, phones):
    if word.endswith("s"):
        phones = re.sub(f"([{SIBILANTS}])[əɪ]z$", r"\1ᵻz", phones)
    if word.endswith("ed"):
        phones = re.sub("([tdT])[əɪ]d$", r"\1ᵻd", phones)
    if word.endswith("est"):
        phones = re.sub("[əɪ]st$", "ᵻst", phones)
    if word.endswith("age"):
        phones = re.sub("əʤ$", "ɪʤ", phones)
    return phones


def checked(word, phones, vocab):
    if not phones or not set(phones) <= vocab:
        raise ValueError(f"Dictionary entry has unsupported phones: {word}")
    return phones


def common_dictionary(source, vocab):
    words = {}
    for line in source.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith(";;;"):
            continue
        word, pronunciation = line.partition(" ")[::2]
        word = re.sub(r"\(\d+\)$", "", word)
        words.setdefault(word, checked(word, "".join(phonemes(pronunciation.split("#", 1)[0])), vocab))
    return words


def book_dictionary(source, known, vocab):
    """Names and older words from public-domain books that the common dictionary lacks."""
    words = {}
    for line in source.read_text(encoding="utf-8").splitlines():
        word, _, pronunciation = line.replace("\t", " ").partition(" ")
        word = word.lower()
        if word not in known and word not in words and re.fullmatch("[a-z']+", word) and pronunciation.strip():
            words[word] = checked(word, stressed("".join(phonemes(pronunciation))), vocab)
    return words


def stress_uk(phones, reference):
    vowels = [index for index, phone in enumerate(phones) if phone in UK_VOWELS]
    stress = {}
    nuclei = [(index, phone) for index, phone in enumerate(reference) if phone in US_VOWELS]
    for order, (index, _) in enumerate(nuclei):
        if index and reference[index - 1] in STRESSES and order < len(vowels):
            stress[vowels[order]] = reference[index - 1]
    if "ˈ" not in stress.values() and vowels:
        strongest = next((index for index in vowels if phones[index] != "ə"), vowels[0])
        stress[strongest] = "ˈ"
    return stress


def uk_sound(phone, following):
    if phone in UK_SOFT:
        return UK_SOFT[phone] + ("j" if following in UK_GLIDES and phone != "ʎ" else "")
    return UK_VOWELS.get(phone) or UK_CONSONANTS[phone]


def careful(word, phones, rank):
    """Prefers "morning" and "don't" over the clipped "mornin'" and "don'", which speakers use as often."""
    clipped = word.endswith("ing") and phones[-1] not in ("ŋ", "ɲ") or word.endswith("t") and phones[-1] not in ("t", "tʲ", "tʰ")
    return not clipped, min(len(phones), 40) if rank >= 0.1 else 0, rank


def british_dictionary(source, american, vocab):
    words = {}
    chosen = {}
    for line in source.read_text(encoding="utf-8").splitlines():
        columns = line.split("\t")
        word, phones = columns[0], columns[-1].split()
        if not phones or "spn" in phones:
            continue
        preference = careful(word, phones, float(columns[1]) if len(columns) > 2 else 1.0)
        if preference <= chosen.get(word, (False, 0, 0)):
            continue
        stress = stress_uk(phones, american.get(word, ""))
        mapped = "".join(
            stress.get(index, "") + uk_sound(phone, following)
            for index, (phone, following) in enumerate(zip(phones, [*phones[1:], ""]))
        )
        chosen[word] = preference
        words[word] = checked(word, swallowed(mapped).replace("ʧɹ", "tɹ").replace("ʤɹ", "dɹ"), vocab)
    return words


def read_tables(source):
    lists, sounds = {"relaxed": set(), "half": set()}, {"sound": {}, "sound-uk": {}}
    for line in source.read_text(encoding="utf-8").splitlines():
        table, _, rest = line.partition("\t")
        if table in lists:
            lists[table].update(rest.split(" "))
        elif table in sounds:
            word, phones = rest.split("\t")
            sounds[table][word] = phones
    return lists, sounds


def soften(words, lists):
    """Takes the stress off small grammar words. The narrator puts it back where a phrase ends on one."""
    for change, table in ((relaxed, "relaxed"), (half, "half")):
        for word in lists[table] & words.keys():
            words[word] = change(words[word])


def dictionaries(common, books, uk, english, vocab):
    lists, sounds = read_tables(english)
    careful = common_dictionary(common, vocab)
    british = british_dictionary(uk, careful, vocab)
    american = {**careful, **book_dictionary(books, careful, vocab)}
    american = {word: everyday(word, phones) for word, phones in american.items()}
    soften(american, lists)
    soften(british, lists)
    for words, table in ((american, "sound"), (british, "sound-uk")):
        words.update({word: checked(word, phones, vocab) for word, phones in sounds[table].items()})
    return american, british
