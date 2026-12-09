#!/usr/bin/env python3
"""Generate the bundled Telugu suggestion assets.

The lexicon is derived from the Telugu word-frequency list published in
wasi-master/wmkeyboard-data. Romanized aliases are generated from that lexicon
and reconciled with the repository's romanized frequency list, so long phonetic
words have real dictionary candidates instead of only rule-based output.

The context model comes from the same repository's bigram and trigram lists,
augmented with common greetings that are rare in that corpus but important in
everyday typing (for example birthday wishes).

Everything is written into APK assets. The keyboard never contacts the network
or uploads typed text at runtime.
"""

from __future__ import annotations

import gzip
import io
import json
import math
import unicodedata
import urllib.request
from collections import defaultdict
from pathlib import Path

BASE_URL = "https://raw.githubusercontent.com/wasi-master/wmkeyboard-data/master/data/te"
ROOT = Path(__file__).resolve().parents[1]
DICTIONARY = ROOT / "app/src/main/assets/ime/dict/te.json"
ALIASES = ROOT / "app/src/main/assets/ime/dict/te_aliases.json"
OUTPUT = ROOT / "app/src/main/assets/ime/nlp/te_context.json"

MAX_DICTIONARY_WORDS = 60000
MAX_WORD_LENGTH = 32
MIN_ROMAN_ALIAS_FREQUENCY = 2
MAX_BIGRAM_CONTEXTS = 6000
MAX_TRIGRAM_CONTEXTS = 12000
TOP_NEXT_WORDS = 10
SCALE = 255

# Greetings and inflections are underrepresented in the source corpus. Give them
# a useful base frequency so they appear in suggestions, while context scoring
# decides when they are actually relevant.
CURATED_DICTIONARY = {
    "\u0C1A\u0C46\u0C2C\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41": 170,
    "\u0C07\u0C02\u0C15\u0C47\u0C02\u0C1F\u0C3F": 150,
    "\u0C2C\u0C3E\u0C17\u0C3E\u0C28\u0C47": 170,
    "\u0C35\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C35\u0C3E": 150,
    "\u0C35\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41": 150,
    "\u0C35\u0C3F\u0C36\u0C47\u0C37\u0C3E\u0C32\u0C41": 140,
    "\u0C05\u0C2F\u0C3F\u0C24\u0C47": 170,
    "\u0C1A\u0C42\u0C21\u0C41": 150,
    "\u0C12\u0C15\u0C1F\u0C3F": 180,
    "\u0C09\u0C28\u0C4D\u0C28\u0C3E\u0C35\u0C3E": 150,
    "\u0C09\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41": 150,
    "\u0C05\u0C21\u0C41\u0C17\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C30\u0C41": 140,
    "\u0C05\u0C21\u0C41\u0C17\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C30\u0C3E": 130,

    "పుట్టినరోజు": 180,
    "పుట్టినరోజున": 160,
    "పుట్టినరోజుకు": 160,
    "పుట్టినరోజుకి": 155,
    "శుభాకాంక్షలు": 210,
    "శుభకాంశాలు": 205,
    "శుభకాంక్షలు": 195,
    "శుభకంశాలు": 190,
    "శుభాకాంక్ష": 185,
    "శుభకాంక్ష": 180,
    "శుభకాంశ": 175,
    "శుభం": 170,
    "శుభాలు": 165,
    "శుభాభినందనలు": 175,
    "శుభాశుభాలు": 160,
    "జన్మదినం": 175,
    "జన్మదిన": 165,
    "జన్మదినాలు": 155,
    "తెలియజేస్తారు": 145,
    "తెలియజేస్తున్నాను": 145,
    "కోరుకుంటున్నాను": 150,
    "కోరుకుంటున్నాము": 145,
    "కోరుకుంటాను": 140,
    "అభినందనలు": 170,
    "అభినందన": 160,
    "శుభోదయం": 180,
    "శుభసాయంత్రం": 170,
    "శుభరాత్రి": 165,
    "శుభయాత్ర": 160,
    "క్షమించండి": 170,
    "ధన్యవాదాలు": 160,
    "ధన్యవాదములు": 150,
    "బాగుంది": 160,
    "బాగున్నారా": 200,
    "చేయలి": 150,
    "చేయాలి": 150,
    "చేస్తున్నావ్": 180,
    "చాలా": 150,
    "థాంక్స్": 200,
    "మెసేజ్": 190,
    "నిన్న": 150,
    "వెళ్ళిపోయాను": 150,
    "ప్లీజ్": 130,
    "వాట్సాప్": 140,
}

# Common romanizations, including the spellings people actually type rather
# than only a strict transliteration of each Telugu word.
CURATED_ALIASES = {
    "namaste": "నమస్తే",
    "namasthe": "నమస్తే",
    "namasthee": "నమస్తే",
    "namasthi": "నమస్తే",
    "manishi": "మనిషి",
    "telugu": "తెలుగు",
    "kooda": "కూడా",
    "koodaa": "కూడా",
    "mariyu": "మరియు",
    "oka": "ఒక",
    "ee": "ఈ",
    "i": "ఈ",
    "dhanyavadalu": "ధన్యవాదాలు",
    "dhanyavaadalu": "ధన్యవాదాలు",
    "dhanyavadamulu": "ధన్యవాదములు",
    "bagundhi": "బాగుంది",
    "bagundi": "బాగుంది",
    "cheyali": "చేయాలి",
    "cheyaali": "చేయాలి",
    "chala": "చాలా",
    "puttinaroju": "పుట్టినరోజు",
    "puttinarooju": "పుట్టినరోజు",
    "puttinarodju": "పుట్టినరోజు",
    "putttinaroju": "పుట్టినరోజు",
    "puttinaroj": "పుట్టినరోజు",
    "puttinaroja": "పుట్టినరోజు",
    "shubhakankshalu": "శుభాకాంక్షలు",
    "subhakankshalu": "శుభాకాంక్షలు",
    "shubhaakankshalu": "శుభాకాంక్షలు",
    "shubhaakaanshalu": "శుభాకాంక్షలు",
    "shubhakamshalu": "శుభకాంశాలు",
    "subhakamshalu": "శుభకాంశాలు",
    "shubhakanshalu": "శుభకాంశాలు",
    "subhakanshalu": "శుభకాంశాలు",
    "shubhakamshaalu": "శుభకాంశాలు",
    "shubhakamshal": "శుభకాంశాలు",
    "shubhakanksha": "శుభాకాంక్ష",
    "shubhakamsha": "శుభకాంశ",
    "subhakanksha": "శుభాకాంక్ష",
    "subhakamsha": "శుభకాంశ",
    "shubham": "శుభం",
    "subham": "శుభం",
    "shubhamu": "శుభం",
    "subhamu": "శుభం",
    "shubhalu": "శుభాలు",
    "subhalu": "శుభాలు",
    "shubhabhinandanlu": "శుభాభినందనలు",
    "shubhabhinandanalu": "శుభాభినందనలు",
    "subhabhinandanlu": "శుభాభినందనలు",
    "abhinandanlu": "అభినందనలు",
    "abhinandanalu": "అభినందనలు",
    "abhinandan": "అభినందన",
    "janmadinam": "జన్మదినం",
    "janmadhinam": "జన్మదినం",
    "janmadinamu": "జన్మదినం",
    "janmadin": "జన్మదిన",
    "janmadinamlu": "జన్మదినాలు",
    "puttinarojuna": "పుట్టినరోజున",
    "puttinarojuku": "పుట్టినరోజుకు",
    "puttinarojuki": "పుట్టినరోజుకి",
    "shubhodhayam": "శుభోదయం",
    "subhodhayam": "శుభోదయం",
    "shubhasayamtram": "శుభసాయంత్రం",
    "subhasayamtram": "శుభసాయంత్రం",
    "shubharatri": "శుభరాత్రి",
    "subharatri": "శుభరాత్రి",
    "shubhayatra": "శుభయాత్ర",
    "subhayatra": "శుభయాత్ర",
    "kshaminchandi": "క్షమించండి",
    "kshamichandi": "క్షమించండి",
    "koreukuntunnanu": "కోరుకుంటున్నాను",
    "koreukuntunnam": "కోరుకుంటున్నాము",
    "teliyajestaru": "తెలియజేస్తారు",
    "teliyajestunnanu": "తెలియజేస్తున్నాను",
    # Common English loanwords and conversational spellings.
    "hello": "హలో",
    "hallo": "హలో",
    "helo": "హలో",
    "thanks": "థాంక్స్",
    "tanks": "థాంక్స్",
    "office": "ఆఫీస్",
    "ofis": "ఆఫీస్",
    "school": "స్కూల్",
    "skool": "స్కూల్",
    "computer": "కంప్యూటర్",
    "komputer": "కంప్యూటర్",
    "message": "మెసేజ్",
    "mesage": "మెసేజ్",
    "english": "ఇంగ్లీష్",
    "inglish": "ఇంగ్లీష్",
    "india": "ఇండియా",
    "bagunnara": "బాగున్నారా",
    "bagunara": "బాగున్నారా",
    "bagunnaraa": "బాగున్నారా",
    "chestunnav": "చేస్తున్నావ్",
    "chestunav": "చేస్తున్నావ్",
    "chestunnavu": "చేస్తున్నావు",
    "ikkada": "ఇక్కడ",
    "palli": "పల్లి",
    "prema": "ప్రేమ",
    "manas": "మనసు",
    "sneham": "స్నేహం",
    "repu": "రేపు",
    "ekkada": "ఎక్కడ",
    "chesanu": "చేశాను",
    "vellipoyanu": "వెళ్ళిపోయాను",
    "ninna": "నిన్న",
    "please": "ప్లీజ్",
    "sorry": "సారీ",
    "college": "కాలేజ్",
    "mobile": "మొబైల్",
    "phone": "ఫోన్",
    "whatsapp": "వాట్సాప్",
}

# Natural phonetic spellings people actually type on a Telugu phonetic keyboard.
# The corpus-derived aliases often use vowel-stripped keys (kastam -> kshtm), so
# these curated entries make everyday words resolve to the right Telugu word.
NATURAL_ALIASES = {
    # Common conversational forms seen in real typing.
    "okati": "\u0C12\u0C15\u0C1F\u0C3F",
    "okate": "\u0C12\u0C15\u0C1F\u0C47",
    "mari": "\u0C2E\u0C30\u0C3F",
    "chudu": "\u0C1A\u0C42\u0C21\u0C41",
    "choodu": "\u0C1A\u0C42\u0C21\u0C41",
    "baagane": "\u0C2C\u0C3E\u0C17\u0C3E\u0C28\u0C47",
    "bagane": "\u0C2C\u0C3E\u0C17\u0C3E\u0C28\u0C47",
    "vunnava": "\u0C35\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C35\u0C3E",
    "vunnaavaa": "\u0C35\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C35\u0C3E",
    "vunnaava": "\u0C35\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C35\u0C3E",
    "vunaava": "\u0C35\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C35\u0C3E",
    "vunnanu": "\u0C35\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41",
    "vunnaanu": "\u0C35\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41",
    "visheshalu": "\u0C35\u0C3F\u0C36\u0C47\u0C37\u0C3E\u0C32\u0C41",
    "visheshulu": "\u0C35\u0C3F\u0C36\u0C47\u0C37\u0C3E\u0C32\u0C41",
    "viseshaalu": "\u0C35\u0C3F\u0C36\u0C47\u0C37\u0C3E\u0C32\u0C41",
    "viseshalu": "\u0C35\u0C3F\u0C36\u0C47\u0C37\u0C3E\u0C32\u0C41",
    "vishesalu": "\u0C35\u0C3F\u0C36\u0C47\u0C37\u0C3E\u0C32\u0C41",
    "chebuthunnanu": "\u0C1A\u0C46\u0C2C\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41",
    "chebutunnanu": "\u0C1A\u0C46\u0C2C\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41",
    "chebuthunanu": "\u0C1A\u0C46\u0C2C\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41",
    "chebutunanu": "\u0C1A\u0C46\u0C2C\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41",
    "chebutunannaanu": "\u0C1A\u0C46\u0C2C\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41",
    "chebuthunnaanu": "\u0C1A\u0C46\u0C2C\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C28\u0C41",
    "aithe": "\u0C10\u0C24\u0C47",
    "ayithe": "\u0C10\u0C24\u0C47",
    "aite": "\u0C10\u0C24\u0C47",
    "iyte": "\u0C10\u0C24\u0C47",
    "aithey": "\u0C10\u0C24\u0C47",
    "inkenti": "\u0C07\u0C02\u0C15\u0C47\u0C02\u0C1F\u0C3F",
    "inkemti": "\u0C07\u0C02\u0C15\u0C47\u0C02\u0C1F\u0C3F",
    "inkemiti": "\u0C07\u0C02\u0C15\u0C47\u0C02\u0C1F\u0C3F",
    "sangatulu": "\u0C38\u0C02\u0C17\u0C24\u0C41\u0C32\u0C41",
    "sangathulu": "\u0C38\u0C02\u0C17\u0C24\u0C41\u0C32\u0C41",
    "sangathlu": "\u0C38\u0C02\u0C17\u0C24\u0C41\u0C32\u0C41",
    "adugutunnaru": "\u0C05\u0C21\u0C41\u0C17\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C30\u0C41",
    "aduguthunnaru": "\u0C05\u0C21\u0C41\u0C17\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C30\u0C41",
    "aduguthunaru": "\u0C05\u0C21\u0C41\u0C17\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C30\u0C41",
    "adugutunaru": "\u0C05\u0C21\u0C41\u0C17\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C30\u0C41",
    "adugutunnara": "\u0C05\u0C21\u0C41\u0C17\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C30\u0C3E",
    "aduguthunnara": "\u0C05\u0C21\u0C41\u0C17\u0C41\u0C24\u0C41\u0C28\u0C4D\u0C28\u0C3E\u0C30\u0C3E",
    "vaddi": "\u0C35\u0C21\u0C4D\u0C21\u0C40",
    "vaddhi": "\u0C35\u0C21\u0C4D\u0C21\u0C40",
    "vaddee": "\u0C35\u0C21\u0C4D\u0C21\u0C40",
    "waddi": "\u0C35\u0C21\u0C4D\u0C21\u0C40",
    "amount": "amount",

    # People and pronouns
    "nenu": "నేను",
    "meeru": "మీరు",
    "nanna": "నాన్న",
    "akka": "అక్క",
    "chelli": "చెల్లి",
    "chelliki": "చెల్లికి",
    "chellelu": "చెల్లెళ్లు",
    "annayya": "అన్నయ్య",
    "vadina": "వదిన",
    "pillalu": "పిల్లలు",
    "bava": "బావ",
    "mama": "మామ",
    "atta": "అత్త",
    "koduku": "కొడుకు",
    "kuthuru": "కూతురు",
    "bidda": "బిడ్డ",
    "bharya": "భార్య",
    "pellam": "పెళ్ళాం",
    "mogudu": "మొగుడు",
    "abbayi": "అబ్బాయి",
    "ammayi": "అమ్మాయి",
    "pelli": "పెళ్ళి",
    # Greetings and everyday native words
    "namaskaram": "నమస్కారం",
    "shubhodayam": "శుభోదయం",
    "santosham": "సంతోషం",
    "santhosham": "సంతోషం",
    "santoshamga": "సంతోషంగా",
    "ishtam": "ఇష్టం",
    "ishtamaina": "ఇష్టమైన",
    "ishtamu": "ఇష్టము",
    "ishtanga": "ఇష్టంగా",
    "kastam": "కష్టం",
    "tondaraga": "తొందరగా",
    "jagratha": "జాగ్రత్త",
    "sare": "సరే",
    "sari": "సరి",
    "ledu": "లేదు",
    "levu": "లేవు",
    "leda": "లేదా",
    "ledaa": "లేదా",
    "vaddu": "వద్దు",
    "randu": "రండి",
    "em": "ఏం",
    "enti": "ఏంటి",
    "evaru": "ఎవరు",
    "evaroo": "ఎవరూ",
    "evariki": "ఎవరికి",
    "evarini": "ఎవరిని",
    "enta": "ఎంత",
    "cheppandi": "చెప్పండి",
    "cheppu": "చెప్పు",
    "cheppina": "చెప్పిన",
    "cheppali": "చెప్పాలి",
    "cheppanu": "చెప్పను",
    "chepparu": "చెప్పారు",
    "artham": "అర్థం",
    "manchi": "మంచి",
    "manchidi": "మంచిది",
    "manchidhi": "మంచిది",
    "manchiga": "మంచిగా",
    "manchivi": "మంచివి",
    "chinna": "చిన్న",
    "pedda": "పెద్ద",
    "kotta": "కొత్త",
    "patha": "పాత",
    "andanga": "అందంగా",
    "andam": "అందం",
    "badha": "బాధ",
    "kopam": "కోపం",
    "nachindi": "నచ్చింది",
    "bagunna": "బాగున్న",
    "konchem": "కొంచెం",
    "chala": "చాలా",
    "chalaa": "చాలా",
    "baga": "బాగా",
    "bagundi": "బాగుంది",
    "unnava": "ఉన్నావా",
    "unnaru": "ఉన్నారు",
    "unnara": "ఉన్నారా",
    "unnanu": "ఉన్నాను",
    "undi": "ఉంది",
    "poyindi": "పోయింది",
    "monna": "మొన్న",
    "ellundi": "ఎల్లుండి",
    "ivvala": "ఇవ్వాళ",
    "roju": "రోజు",
    "udayam": "ఉదయం",
    "sayantram": "సాయంత్రం",
    "ganta": "గంట",
    "nimisham": "నిమిషం",
    "intlo": "ఇంట్లో",
    "lopala": "లోపల",
    "duram": "దూరం",
    "ekkada": "ఎక్కడ",
    "ekkadiki": "ఎక్కడికి",
    "eppudu": "ఎప్పుడు",
    "enduku": "ఎందుకు",
    "ela": "ఎలా",
    "neellu": "నీళ్ళు",
    "annam": "అన్నం",
    "pappu": "పప్పు",
    "kura": "కూర",
    "biyyam": "బియ్యం",
    "nune": "నూనె",
    "karam": "కారం",
    "mirchi": "మిర్చి",
    "battalu": "బట్టలు",
    "tiffin": "టిఫిన్",
    "coffee": "కాఫీ",
    "tea": "టీ",
    "pani": "పని",
    "gadi": "గది",
    "dabbulu": "డబ్బులు",
    # Verbs and inflections
    "vachanu": "వచ్చాను",
    "vachadu": "వచ్చాడు",
    "vachindi": "వచ్చింది",
    "vastanu": "వస్తాను",
    "vastunnanu": "వస్తున్నాను",
    "vastunnav": "వస్తున్నావ్",
    "veldam": "వెళ్దాం",
    "potunnanu": "పోతున్నాను",
    "tinanu": "తిన్నాను",
    "tintunnanu": "తింటున్నాను",
    "tintunnav": "తింటున్నావ్",
    "padukuntunnanu": "పడుకుంటున్నాను",
    "lestunnanu": "లేస్తున్నాను",
    "chustunnanu": "చూస్తున్నాను",
    "chusanu": "చూశాను",
    "chudandi": "చూడండి",
    "vintunnanu": "వింటున్నాను",
    "matladutunnanu": "మాట్లాడుతున్నాను",
    "matladanu": "మాట్లాడాను",
    "chesadu": "చేశాడు",
    "chesindi": "చేసింది",
    "chestunnanu": "చేస్తున్నాను",
    "chestunnaru": "చేస్తున్నారు",
    "cheyandi": "చేయండి",
    "vellipoyadu": "వెళ్ళిపోయాడు",
    "vellipoyindi": "వెళ్ళిపోయింది",
    # English loanwords used in Telugu chat
    "hospital": "హాస్పిటల్",
    "bus": "బస్",
    "car": "కార్",
    "auto": "ఆటో",
    "bike": "బైక్",
    "ticket": "టికెట్",
    "tickets": "టికెట్లు",
    "tikketlu": "టిక్కెట్లు",
    "tikkettu": "టిక్కెట్",
    "time": "టైమ్",
    "date": "డేట్",
    "data": "డేటా",
    "class": "క్లాస్",
    "classu": "క్లాసు",
    "classlu": "క్లాసులు",
    "classmate": "క్లాస్మేట్",
    "exam": "ఎగ్జామ్",
    "pareeksha": "పరీక్ష",
    "pariksha": "పరీక్ష",
    "book": "బుక్",
    "paper": "పేపర్",
    "paperu": "పేపరు",
    "papers": "పేపర్లు",
    "bag": "బ్యాగ్",
    "water": "వాటర్",
    "shop": "షాప్",
    "bank": "బ్యాంక్",
    "room": "రూమ్",
    "light": "లైట్",
    "current": "కరెంట్",
    "charger": "ఛార్జర్",
    "battery": "బ్యాటరీ",
    "network": "నెట్వర్క్",
    "balance": "బ్యాలెన్స్",
    "recharge": "రీచార్జ్",
    "friend": "ఫ్రెండ్",
    "teacher": "టీచర్",
    "student": "స్టూడెంట్",
    "love": "లవ్",
    "happy": "హ్యాపీ",
    "birthday": "బర్త్డే",
}

# Frequencies for everyday words that may be missing from the source corpus.
NEW_WORD_FREQUENCIES = {
    "ఏంటి": 150,
    "ఎగ్జామ్": 140,
    "బ్యాగ్": 140,
    "కరెంట్": 140,
    "లైట్": 140,
    "ఛార్జర్": 135,
    "బ్యాటరీ": 135,
    "నెట్వర్క్": 135,
    "బ్యాలెన్స్": 135,
    "రీచార్జ్": 135,
    "ఫ్రెండ్": 150,
    "టీచర్": 145,
    "స్టూడెంట్": 145,
    "లవ్": 140,
    "హ్యాపీ": 145,
    "బర్త్డే": 145,
    "ఇవ్వాళ": 140,
    "ఎల్లుండి": 130,
    "మొన్న": 140,
    "జాగ్రత్త": 140,
    "తొందరగా": 140,
}

# Hand-curated contexts make the birthday phrase work regardless of whether the
# source corpus happened to keep those low-frequency bigrams after filtering.
CURATED_CONTEXTS = {
    "పుట్టినరోజు": {
        "శుభాకాంక్షలు": 255,
        "శుభకాంశాలు": 245,
        "సందర్భంగా": 235,
        "శుభాకాంక్ష": 220,
        "శుభకాంక్ష": 215,
        "శుభం": 205,
        "శుభాలు": 195,
        "శుభాభినందనలు": 190,
        "అభినందనలు": 185,
        "శుభకాంశ": 180,
    },
    "పుట్టిన|రోజు": {
        "సందర్భంగా": 255,
        "శుభాకాంక్షలు": 245,
        "శుభకాంశాలు": 235,
        "శుభం": 210,
        "శుభాలు": 200,
        "శుభాకాంక్ష": 190,
        "శుభకాంక్ష": 185,
        "అభినందనలు": 180,
    },
    "శుభాకాంక్షలు": {
        "తెలిపారు": 255,
        "తెలియజేస్తారు": 245,
        "కోరుకుంటున్నాను": 230,
        "కోరుకుంటున్నాము": 220,
        "ఉండాలని": 200,
        "శుభం": 185,
        "కలుగుతుంది": 175,
    },
    "శుభకాంశాలు": {
        "తెలిపారు": 255,
        "తెలియజేస్తారు": 245,
        "కోరుకుంటున్నాను": 230,
        "కోరుకుంటున్నాము": 220,
        "ఉండాలని": 200,
        "శుభం": 185,
        "కలుగుతుంది": 175,
    },
    "శుభం": {
        "కలుగుతుంది": 255,
        "కలుగుతాయి": 230,
        "తెలియని": 205,
        "శుభాలు": 180,
    },
    "జన్మదినం": {
        "సందర్భంగా": 255,
        "శుభాకాంక్షలు": 245,
        "శుభకాంశాలు": 235,
        "అభినందనలు": 220,
        "శుభం": 190,
    },
}

CONSONANTS = {
    "\u0c15": "k", "\u0c16": "kh", "\u0c17": "g", "\u0c18": "gh",
    "\u0c19": "ng", "\u0c1a": "c", "\u0c1b": "ch", "\u0c1c": "j",
    "\u0c1d": "jh", "\u0c1e": "ny", "\u0c1f": "t", "\u0c20": "th",
    "\u0c21": "d", "\u0c22": "dh", "\u0c23": "n", "\u0c24": "t",
    "\u0c25": "th", "\u0c26": "d", "\u0c27": "dh", "\u0c28": "n",
    "\u0c2a": "p", "\u0c2b": "ph", "\u0c2c": "b", "\u0c2d": "bh",
    "\u0c2e": "m", "\u0c2f": "y", "\u0c30": "r", "\u0c32": "l",
    "\u0c33": "l", "\u0c35": "v", "\u0c36": "sh", "\u0c37": "sh",
    "\u0c38": "s", "\u0c39": "h",
}
VOWEL_SIGNS = {
    "\u0c3e": "a", "\u0c3f": "i", "\u0c40": "ii", "\u0c41": "u",
    "\u0c42": "uu", "\u0c43": "ri", "\u0c44": "rri", "\u0c46": "e",
    "\u0c47": "ee", "\u0c48": "ai", "\u0c4a": "o", "\u0c4b": "oo",
    "\u0c4c": "au",
}
STANDALONE_VOWELS = {
    "\u0c05": "a", "\u0c06": "aa", "\u0c07": "i", "\u0c08": "ee",
    "\u0c09": "u", "\u0c0a": "oo", "\u0c0b": "ri", "\u0c0c": "rri",
    "\u0c0e": "e", "\u0c0f": "ee", "\u0c10": "ai", "\u0c12": "o",
    "\u0c13": "oo", "\u0c14": "au",
}

ROMAN_CLUSTERS = [
    ("ksh", "\u0c15\u0c4d\u0c37"), ("jny", "\u0c1c\u0c4d\u0c1e"),
    ("sth", "\u0c38\u0c4d\u0c24"), ("st", "\u0c38\u0c4d\u0c24"),
    ("thr", "\u0c25\u0c4d\u0c30"), ("khr", "\u0c16\u0c4d\u0c30"),
    ("ghr", "\u0c18\u0c4d\u0c30"), ("ndh", "\u0c28\u0c4d\u0c27"),
    ("bhr", "\u0c2d\u0c4d\u0c30"), ("mbh", "\u0c2e\u0c4d\u0c2d"),
    ("kr", "\u0c15\u0c4d\u0c30"), ("gr", "\u0c17\u0c4d\u0c30"),
    ("tr", "\u0c24\u0c4d\u0c30"), ("dr", "\u0c26\u0c4d\u0c30"),
    ("dhr", "\u0c27\u0c4d\u0c30"), ("nr", "\u0c28\u0c4d\u0c30"),
    ("pr", "\u0c2a\u0c4d\u0c30"), ("br", "\u0c2c\u0c4d\u0c30"),
    ("mr", "\u0c2e\u0c4d\u0c30"), ("vr", "\u0c35\u0c4d\u0c30"),
    ("sr", "\u0c38\u0c4d\u0c30"), ("hr", "\u0c39\u0c4d\u0c30"),
    ("nd", "\u0c28\u0c4d\u0c26"),
]
ROMAN_CONSONANTS = [
    ("tth", "\u0c20"), ("ddh", "\u0c22"), ("chh", "\u0c1b"),
    ("shh", "\u0c37"), ("kh", "\u0c16"), ("gh", "\u0c18"),
    ("ng", "\u0c19"), ("ch", "\u0c1b"), ("jh", "\u0c1d"),
    ("ny", "\u0c1e"), ("tt", "\u0c1f"), ("th", "\u0c25"),
    ("dd", "\u0c21"), ("dh", "\u0c27"), ("nn", "\u0c23"),
    ("ph", "\u0c2b"), ("bh", "\u0c2d"), ("ll", "\u0c33"),
    ("sh", "\u0c36"), ("k", "\u0c15"), ("g", "\u0c17"),
    ("c", "\u0c1a"), ("j", "\u0c1c"), ("t", "\u0c24"),
    ("d", "\u0c26"), ("n", "\u0c28"), ("p", "\u0c2a"),
    ("b", "\u0c2c"), ("m", "\u0c2e"), ("y", "\u0c2f"),
    ("r", "\u0c30"), ("l", "\u0c32"), ("v", "\u0c35"),
    ("s", "\u0c38"), ("h", "\u0c39"), ("f", "\u0c2b"),
    ("w", "\u0c35"), ("z", "\u0c1c"),
]
ROMAN_SIGNS = [
    ("aa", "\u0c3e"), ("ee", "\u0c47"), ("oo", "\u0c4b"),
    ("ai", "\u0c48"), ("au", "\u0c4c"), ("ou", "\u0c4c"),
    ("ri", "\u0c43"), ("i", "\u0c3f"), ("u", "\u0c41"),
    ("e", "\u0c46"), ("o", "\u0c4a"), ("a", ""),
]
ROMAN_STANDALONE = [
    ("aa", "\u0c06"), ("ee", "\u0c08"), ("oo", "\u0c13"),
    ("ai", "\u0c10"), ("au", "\u0c14"), ("ou", "\u0c14"),
    ("ri", "\u0c0b"), ("a", "\u0c05"), ("i", "\u0c07"),
    ("u", "\u0c09"), ("e", "\u0c0f"), ("o", "\u0c12"),
]
ROMAN_CLUSTERS.sort(key=lambda item: -len(item[0]))
ROMAN_CONSONANTS.sort(key=lambda item: -len(item[0]))
ROMAN_SIGNS.sort(key=lambda item: -len(item[0]))
ROMAN_STANDALONE.sort(key=lambda item: -len(item[0]))


def read_gzip(name: str):
    with urllib.request.urlopen(f"{BASE_URL}/{name}", timeout=120) as response:
        compressed = gzip.GzipFile(fileobj=io.BytesIO(response.read()), mode="rb")
        return io.TextIOWrapper(compressed, encoding="utf-8")


def frequency_parts(line: str) -> tuple[str, int] | None:
    parts = line.rstrip("\n").rsplit(" ", 1)
    if len(parts) != 2:
        return None
    try:
        return parts[0], int(parts[1])
    except ValueError:
        return None


def load_frequency_dictionary() -> dict[str, int]:
    counts: dict[str, int] = {}
    for line in read_gzip("te_full.txt.gz"):
        parsed = frequency_parts(line)
        if parsed is None:
            continue
        word, count = parsed
        word = unicodedata.normalize("NFC", word)
        if not 1 <= len(word) <= MAX_WORD_LENGTH:
            continue
        if not all("\u0c00" <= char <= "\u0c7f" for char in word):
            continue
        if not any("\u0c05" <= char <= "\u0c39" for char in word):
            continue
        counts[word] = max(counts.get(word, 0), count)

    top = sorted(counts.items(), key=lambda item: (-item[1], item[0]))[:MAX_DICTIONARY_WORDS]
    maximum = max((count for _, count in top), default=1)
    divisor = math.log1p(maximum)
    dictionary = {
        word: max(1, min(SCALE, round(20 + 200 * math.log1p(count) / divisor)))
        for word, count in top
    }
    return dictionary


def load_roman_frequencies() -> dict[str, int]:
    frequencies: dict[str, int] = {}
    for line in read_gzip("te_rom_v2.txt.gz"):
        parsed = frequency_parts(line)
        if parsed is None:
            continue
        alias = parsed[0].lower()
        if not 1 <= len(alias) <= MAX_WORD_LENGTH:
            continue
        if not all(char.isascii() and (char.isalpha() or char == "'") for char in alias):
            continue
        frequencies[alias] = max(frequencies.get(alias, 0), parsed[1])
    return frequencies


def telugu_to_roman(word: str, doubled: bool = False, anusvara_n: bool = False) -> str:
    out: list[str] = []
    previous_was_consonant = False
    for char in word:
        if char in CONSONANTS:
            base = CONSONANTS[char]
            if doubled and previous_was_consonant and out and out[-1].endswith(base):
                out.append(base)
            out.append(base)
            previous_was_consonant = True
        elif char in VOWEL_SIGNS:
            out.append(VOWEL_SIGNS[char])
            previous_was_consonant = False
        elif char in STANDALONE_VOWELS:
            out.append(STANDALONE_VOWELS[char])
            previous_was_consonant = False
        elif char == "\u0c02":
            out.append("n" if anusvara_n else "m")
            previous_was_consonant = False
        elif char == "\u0c03":
            out.append("h")
            previous_was_consonant = False
        elif char == "\u0c4d":
            previous_was_consonant = True
        elif char.isdigit():
            out.append(char)
            previous_was_consonant = False
    return "".join(out)


def consonant_for(key: str, variant: int) -> str:
    base = next((glyph for roman, glyph in ROMAN_CONSONANTS if roman == key), "")
    if key == "th":
        return "\u0c24" if variant in (1, 2, 3) else "\u0c25"
    if key == "t":
        return "\u0c1f" if variant in (1, 3) else "\u0c24"
    if key == "d":
        return "\u0c21" if variant in (2, 3) else "\u0c26"
    if key == "sh":
        return "\u0c37" if variant in (1, 2) else "\u0c36"
    if key == "n":
        return "\u0c23" if variant in (1, 3) else "\u0c28"
    return base


def sign_for(key: str, variant: int) -> str:
    base = next((glyph for roman, glyph in ROMAN_SIGNS if roman == key), "")
    if key == "i" and variant in (1, 2):
        return "\u0c47"
    if key == "u" and variant in (1, 2):
        return "\u0c4b"
    return base


def standalone_for(key: str, variant: int) -> str:
    base = next((glyph for roman, glyph in ROMAN_STANDALONE if roman == key), "")
    if key == "i" and variant in (1, 2):
        return "\u0c08"
    if key == "u" and variant in (1, 2):
        return "\u0c13"
    return base


def roman_to_telugu(raw: str, variant: int = 0) -> str:
    raw = raw.lower()
    out: list[str] = []
    index = 0
    while index < len(raw):
        cluster = next((item for item in ROMAN_CLUSTERS if raw.startswith(item[0], index)), None)
        if cluster is not None:
            out.append(cluster[1])
            index += len(cluster[0])
            sign = next((item for item in ROMAN_SIGNS if raw.startswith(item[0], index)), None)
            if sign is not None:
                out.append(sign_for(sign[0], variant))
                index += len(sign[0])
            continue

        consonant = next((item for item in ROMAN_CONSONANTS if raw.startswith(item[0], index)), None)
        if consonant is not None:
            out.append(consonant_for(consonant[0], variant))
            index += len(consonant[0])
            sign = next((item for item in ROMAN_SIGNS if raw.startswith(item[0], index)), None)
            if sign is not None:
                out.append(sign_for(sign[0], variant))
                index += len(sign[0])
            elif consonant[0] == "m" and index == len(raw):
                out.append("\u0c02")
            else:
                out.append("\u0c4d")
            continue

        vowel = next((item for item in ROMAN_STANDALONE if raw.startswith(item[0], index)), None)
        if vowel is not None:
            out.append(standalone_for(vowel[0], variant))
            index += len(vowel[0])
            continue

        out.append(raw[index])
        index += 1
    return "".join(out)


def valid_alias(alias: str) -> bool:
    return (
        1 <= len(alias) <= MAX_WORD_LENGTH
        and all(char.isascii() and (char.isalpha() or char == "'") for char in alias)
    )


def alias_variants(alias: str) -> set[str]:
    base = alias.lower()
    out = {base}
    folded = (
        base.replace("aa", "a")
        .replace("ee", "i")
        .replace("ii", "i")
        .replace("oo", "u")
        .replace("uu", "u")
        .replace("ou", "u")
    )
    out.add(folded)
    if base.startswith("vu"):
        out.add("u" + base[2:])
    if folded.startswith("vu"):
        out.add("u" + folded[2:])
    if base.startswith("vo"):
        out.add("o" + base[2:])
    out.add(base.replace("iy", "i"))
    out.add(folded.replace("iy", "i"))
    if base.endswith("te") and len(base) > 2:
        out.add(base[:-2] + "the")
    if base.endswith("the") and len(base) > 3:
        out.add(base[:-3] + "te")
    if base.endswith("ti") and len(base) > 2:
        out.add(base[:-2] + "di")
    if base.endswith("di") and len(base) > 2:
        out.add(base[:-2] + "ti")
    if "nn" in base:
        out.add(base.replace("nn", "n"))
    if "ll" in base:
        out.add(base.replace("ll", "l"))
    # Common Telugu progressive verb spellings: tunnaru/tunnanu/thunnaru...
    for src, dsts in (
        ("thunn", ["tunn", "dunn"]),
        ("tunn", ["thunn", "dunn"]),
        ("dunn", ["tunn"]),
    ):
        if src in base:
            for dst in dsts:
                out.add(base.replace(src, dst))
    return {v for v in out if valid_alias(v)}


def build_aliases(dictionary: dict[str, int], roman_frequencies: dict[str, int]) -> dict[str, str]:
    aliases: dict[str, str] = {}
    for alias, word in CURATED_ALIASES.items():
        if word in dictionary:
            aliases[alias] = word

    # Higher-frequency dictionary words win when a short romanization is ambiguous.
    for word in sorted(dictionary, key=lambda item: (-dictionary[item], item)):
        variants = {
            telugu_to_roman(word),
            telugu_to_roman(word, doubled=True),
            telugu_to_roman(word, anusvara_n=True),
            telugu_to_roman(word, doubled=True, anusvara_n=True),
        }
        expanded: set[str] = set()
        for alias in variants:
            expanded.update(alias_variants(alias))
        for alias in sorted(expanded, key=lambda item: (len(item), item)):
            aliases.setdefault(alias, word)

    # Reconcile real romanized spellings from the companion corpus. These catch
    # natural spellings that strict transliteration of the Telugu form misses.
    for alias, _ in sorted(roman_frequencies.items(), key=lambda item: (-item[1], item[0])):
        if alias in aliases or not valid_alias(alias):
            continue
        for variant in range(4):
            word = roman_to_telugu(alias, variant)
            if word in dictionary:
                for key in alias_variants(alias):
                    aliases.setdefault(key, word)
                break

    # Natural spellings and curated aliases always win over generated variants.
    for alias, word in {**CURATED_ALIASES, **NATURAL_ALIASES}.items():
        if word in dictionary:
            for key in alias_variants(alias):
                aliases[key] = word
            aliases[alias] = word
    return aliases


def load_ngrams(name: str, n: int, allowed: set[str]) -> dict[str, dict[str, int]]:
    counts: dict[str, dict[str, int]] = defaultdict(lambda: defaultdict(int))
    for line in read_gzip(name):
        parts = line.rstrip("\n").split(" ")
        if len(parts) != n + 1:
            continue
        words = [unicodedata.normalize("NFC", word) for word in parts[:n]]
        try:
            count = int(parts[n])
        except ValueError:
            continue
        next_word = words[-1]
        if next_word not in allowed:
            continue
        context = "|".join(words[:-1])
        counts[context][next_word] += count
    return counts


def context_weight(next_words: dict[str, int]) -> int:
    return sum(next_words.values())


def compact(counts: dict[str, dict[str, int]], limit: int) -> dict[str, dict[str, int]]:
    result: dict[str, dict[str, int]] = {}
    for context in sorted(counts, key=lambda key: -context_weight(counts[key]))[:limit]:
        next_words = counts[context]
        top = sorted(next_words.items(), key=lambda item: (-item[1], item[0]))[:TOP_NEXT_WORDS]
        maximum = max(count for _, count in top)
        result[context] = {
            word: max(1, round(count * SCALE / maximum))
            for word, count in top
        }
    return result


def write_json(path: Path, value: object) -> None:
    raw = json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    path.write_bytes(raw)


def main() -> None:
    dictionary = load_frequency_dictionary()
    for word, frequency in {**CURATED_DICTIONARY, **NEW_WORD_FREQUENCIES}.items():
        dictionary[word] = max(dictionary.get(word, 0), frequency)

    roman_frequencies = load_roman_frequencies()
    aliases = build_aliases(dictionary, roman_frequencies)

    allowed = set(dictionary)
    bigrams = load_ngrams("te_bigrams.txt.gz", 2, allowed)
    trigrams = load_ngrams("te_trigrams.txt.gz", 3, allowed)

    model = compact(bigrams, MAX_BIGRAM_CONTEXTS)
    model.update(compact(trigrams, MAX_TRIGRAM_CONTEXTS))
    for context, next_words in CURATED_CONTEXTS.items():
        merged = dict(model.get(context, {}))
        for word, score in next_words.items():
            merged[word] = max(merged.get(word, 0), score)
        model[context] = dict(
            sorted(merged.items(), key=lambda item: (-item[1], item[0]))[:TOP_NEXT_WORDS]
        )

    write_json(DICTIONARY, dictionary)
    write_json(ALIASES, aliases)
    write_json(OUTPUT, model)

    print(f"dictionary: {len(dictionary)} words")
    print(f"aliases: {len(aliases)} entries")
    print(f"bigram contexts: {len(bigrams)} -> {MAX_BIGRAM_CONTEXTS}")
    print(f"trigram contexts: {len(trigrams)} -> {MAX_TRIGRAM_CONTEXTS}")
    print(f"wrote {OUTPUT.relative_to(ROOT)}: {len(model)} contexts")


if __name__ == "__main__":
    main()
