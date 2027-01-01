# Word28

Anglické slovíčka na ploche Androidu: slovo alebo fráza, slovenský preklad a vzorová veta na **priehľadnom widgete**, ktorý sa sám mení. Od [dvaosem](https://dvaosem.com).

**Stiahnuť:** https://github.com/dvaosem/word28/releases/latest/download/word28.apk (Android 8+, pri prvej inštalácii povoľ neznáme aplikácie; ďalšie verzie si appka ponúkne sama)

## Čo vie
- Widget: priehľadné alebo farebné pozadie, farba, písmo, veľkosť, zarovnanie, tieň, reproduktor na prečítanie, skúšanie (preklad až po ťuknutí)
- Rotácia: 15 minút až 1 deň, náhodne bez opakovania alebo podľa zoznamu, nočný pokoj, kategórie, obľúbené, vynechanie naučených
- Slová dňa: widget cez deň ukazuje 10 slov a večerný kvíz skúša práve tie. Čo vieš, ide do Poznám, čo nevieš, sa vráti v ďalších dňoch (najviac polovica dňa, zvyšok je nový). Tlačidlá Viem / Neviem v appke aj na widgete
- Kvíz: 10 otázok, séria dní, denná notifikácia v zvolenom čase
- Pridanie slova z inej appky cez Zdieľať alebo ponuku pri označenom texte
- Zoznam: pridať, upraviť, zmazať, hľadať, prečítať nahlas
- Import CSV, TXT, JSON alebo vloženého textu; export CSV (Excel) a úplná záloha JSON
- Nové slová z `dvaosem.com/word28/words.json` bez novej inštalácie

## Ako je to postavené
- `web/` je celé rozhranie (jeden `index.html`) a základný zoznam `words.json`. Je pribalené v APK, takže appka funguje bez internetu; to isté beží na dvaosem.com/word28/
- `app/` je Android časť v Kotline: `Store` (slová, nastavenia, rotácia), `WordWidget`, `MainActivity` (WebView + mostík `Word28`), `UpdateManager`
- Každý push do `main` zostaví APK a vydá release `build-N`. Zmena iba vo `web/words.json` build nespúšťa, stačí ju nahrať na hosting. **Živý zoznam na hostingu je hlavný:** každý týždeň doň pribúdajú slová, preto ho pred úpravou v repozitári najprv stiahni

## Testy
`./gradlew testDebugUnitTest` kreslí widget vo viacerých veľkostiach a kontroluje rotáciu.

## Pred vydaním na Google Play
- nový súkromný podpisový kľúč (`app/debug.keystore` je verejný)
- odstrániť povolenie `USE_EXACT_ALARM`, Play ho dovoľuje len budíkom a kalendárom
