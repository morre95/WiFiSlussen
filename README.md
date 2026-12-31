# WiFiSlussen

WiFiSlussen loggar in på captive-portaler för Wi-Fi-nät som du har godkänt. Telefonen behöver redan vara ansluten till nätet. Ange portalkontot i appen och hantera själva Wi-Fi-anslutningen i Android.

## Bygg och installera

Du behöver Android 13 eller senare på telefonen. Använd JDK 21, Android SDK Platform 36 och Build Tools 36.0.0 för bygget. Öppna projektroten i Android Studio eller ange SDK-sökvägen via `ANDROID_HOME` eller `sdk.dir` i en lokal `local.properties`.

```sh
./gradlew assembleDebug test
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

För `adb install` behöver du en ansluten emulator eller en telefon med USB-felsökning. Du kan också öppna APK-filen direkt på telefonen. Windows använder `gradlew.bat`. GitHub Actions bygger samma debug-APK vid push och pull request.

## Första användningen

1. Öppna **WiFiSlussen** och välj **Aktivera bevakning**. Ge tillgång till enheter i närheten och exakt plats. Låt Androids platsfunktion vara på för att nätverksnamnet ska vara läsbart. Tillåt aviseringar för att upptäcka nya portaler med appen i bakgrunden.
2. Vanliga HTML-formulär och Sophos fungerar i bakgrunden utan tillgänglighetstjänst. Om du tidigare aktiverat **WiFiSlussen • Formulär** kan du stänga av den i Androids inställningar.
3. Anslut telefonen till Wi-Fi. När Android upptäcker en portal visas **Godkänn nätet?** i appen. Öppna aviseringen om appen ligger i bakgrunden. Kontrollera SSID, portaltyp och hela HTTPS-adressen med nätägaren. Ange dina uppgifter och välj **Ja, godkänn**. Utan en sparad profil behöver appen uppgifterna första gången.
4. Nästa gång samma nät kräver inloggning försöker appen själv. **Nej, fråga inte igen** sparar ett lokalt avslag. Du kan godkänna nätet senare med **+ Lägg till**.

Bevakning är en användarstartad förgrundstjänst med en löpande avisering. Pausa med reglaget på startsidan. Starta bevakningen igen efter omstart eller tvångsstopp. Androids låsskärm, begränsningar för bakgrundsstart och tillverkarens batterisparläge kan hindra formulärvyn från att öppnas automatiskt. Om nätet behöver mänsklig bekräftelse, öppna Androids vanliga inloggningssida.

### Lägg till eller ändra en profil manuellt

Välj **+ Lägg till** och skriv nätets exakta namn, inklusive stora och små bokstäver. Välj inloggningssätt.

- **Sophos** använder `https://portal.example:8090/login.xml` som exempel. Appen behåller värd och port, sätter sökvägen till `/login.xml` och skickar ett formulärkodat POST-anrop med `mode=191`.
- **Formulär** hämtar inloggningssidan över Wi-Fi och skickar ett entydigt POST-formulär med användarnamn, lösenord, dolda fält och tillfälliga cookies till samma HTTPS-värd och port. Det gäller även befintliga `FORM`-profiler. Formulär med exempelvis samtyckesrutor eller krav på engångskod behöver manuell inloggning.
- **Använd formulärhjälpen i en synlig vy** är ett frivilligt läge för samma formulär. Det kräver att **WiFiSlussen • Formulär** är aktiv under Androids tillgänglighetsinställningar. Tjänsten fyller bara i WiFiSlussens egen vy. Avbryter du vyn skickas inga uppgifter.

Ange användarnamn och lösenord. **Spara profil** godkänner och väljer kontot. Flera användarnamn kan ha samma SSID. **Använd automatiskt** byter konto utan att prova alternativa konton vid ett avslag. **Redigera** ändrar profilen. **Radera** tar bort ett konto. När det sista kontot tas bort sparas ett avslag för nätet.

### Export och import

**Exportera JSON** öppnar Androids dokumentväljare. **Filen innehåller lösenord i klartext.** Välj en skyddad lokal plats och ta bort filen när den inte behövs. **Importera JSON** visar nät och adresser innan du godkänner dem. Importen avbryts i sin helhet vid ogiltiga värden eller om något konto redan finns. Filen får vara högst 2 MB. Avslag och community-data följer inte med. Det finns ingen automatisk synk.

## Hur bevakningen fungerar

- [ConnectivityManager](https://developer.android.com/develop/connectivity/network-ops/reading-network-state) följer bästa Wi-Fi-anslutningen även när mobilnätet är standardväg. `FLAG_INCLUDE_LOCATION_INFO` gör att Android kan lämna ut SSID via `WifiInfo`. Appen läser inga koordinater.
- En ny okänd portal ger ett enstaka anonymt HTTP-anrop till `connectivitycheck.gstatic.com/generate_204` för att hitta portalens omdirigering. Förslaget bygger på den eventuella HTTPS-sidan. Om nätet släpper igenom anropet eller bara visar en HTTP-adress kan du ange HTTPS-adressen själv. Ingen återkommande kontroll körs.
- Från formulärets HTTPS-adress följer appen högst fem omdirigeringar via HTTP-svar eller HTML (`meta refresh`). Endast GET till samma HTTPS-värd och port tillåts. Appen stoppar vid loopar eller otydliga mål. Den hämtar nya sessionskakor och dolda fält vid varje försök.
- Portalsvar kan visa avslag även vid HTTP 200. Appen tolkar bland annat Sophos XML (`LOGIN`, `LIVE`, `CHALLENGE` och meddelanden i CDATA) och formulärfältet `err_flag`. Felaktiga uppgifter, spärrade konton, nådda gränser och HTTP 429 stoppar försöken. HTTP 408 och serverfel tillåter nya försök. Efter ett tydligt godkännande väntar appen på Androids validering utan att skicka lösenordet igen.
- På ett godkänt nät startar `NET_CAPABILITY_CAPTIVE_PORTAL` inloggningen direkt. Om bara `NET_CAPABILITY_VALIDATED` försvinner väntar appen tre sekunder. Vid fortsatt avbrott gör den en anonym kontroll mot samma kontrolladress som vid upptäckt. Kontrollen får ta högst sju sekunder. En omdirigering till profilens HTTPS-värd och port tillåter ett inloggningsförsök via den sparade adressen. Vid exempelvis timeout, DNS-fel, HTTP 204 eller fel värd väntar appen på en ny signal från Android utan att skicka kontouppgifter eller fortsätta kontrollera nätet.
- OkHttp använder Wi-Fi-nätets DNS och socketfabrik. Lösenord skickas bara över HTTPS. POST-omdirigeringar följs aldrig. Ett kopierat SSID räcker alltså inte för att välja en annan server. Ett enskilt portalanrop får ta 25 sekunder och hämtningen av formuläret inklusive omdirigeringar högst 45 sekunder.
- Vid tillfälliga fel gör appen högst fem försök per avbrott med 2, 4, 8 och 16 sekunders väntan. När portalen svarar utan tydligt besked får Android dessutom 20 sekunder att bekräfta anslutningen. Ett nytt försök efter ett sådant svar kräver att Android fortfarande signalerar en portal. Växlingar mellan avbrott och portalsignal återställer inte räknaren. Ett tydligt avslag, certifikatfel eller avbrutet formulär stoppar försöken. Ny validering avbryter serien och uppdaterar `lastLoginAt` efter ett skickat försök. Nätbyte eller ändrat aktivt konto avbryter också pågående arbete.
- Room 3 använder [SQLCipher för Android](https://github.com/sqlcipher/sqlcipher-android) med en slumpad databasnyckel som skyddas av en icke-exporterbar AES-nyckel i [Android Keystore](https://developer.android.com/privacy-and-security/keystore). Filen med den inpackade nyckeln ligger i `noBackupFilesDir`. Tabellerna `profiles`, `ignored` och `community` är krypterade. Profiler identifieras av `(ssid, username)` och innehåller även portalens adress och ett kontoval. Du behöver en egen export om du avinstallerar appen eller rensar dess data.

## Frivilliga förslag från nätägaren

[WiGLE:s CSV-format](https://api.wigle.net/csvFormat.html) beskriver observerade nät och saknar lösenordsfält. WiFiSlussen har därför ingen WiGLE-lösenordsdump eller inbyggd källa. En nätägare kan publicera en regional JSON-fil med offentliga gästkoder för sin egen portal. Använd endast en källa som du har rätt att använda.

Under **Inställningar → Community** anger du filens HTTPS-adress utan frågeparametrar, exempelvis `https://portal.example:8090/guest-se.json`, och regionen `SE`. Välj **Uppdatera community-data**. Filen kan se ut så här.

```json
{
  "region": "SE",
  "publicGuestCodes": [
    {
      "ssid": "Exempel Gäst",
      "bssid": "",
      "encryption": "Open",
      "password": "exempelkod",
      "lastSeen": 1796083200000
    }
  ]
}
```

WorkManager hämtar bara filen efter knapptryckning. Inget SSID, BSSID eller platsvärde skickas. En giltig fil ersätter hela den lokala katalogen i en transaktion. Regionen måste matcha och det får finnas högst en rad per SSID, 10 000 rader och 2 MB. `lastSeen` anges i millisekunder sedan Unix-epoken. Ingen automatisk uppdatering sker.

För ett nytt nät med samma SSID, HTTPS-värd och port som filens källa kan du själv välja den föreslagna koden på godkännandekortet. Ange ditt användarnamn och godkänn för att kopiera koden till en egen profil. Inloggningsmotorn läser aldrig tabellen `community`. Ändring eller radering av katalogen påverkar inte godkända profiler.

## Versioner och verifiering

Stabila utgåvor kontrollerades den 31 december 2026 via versionsmetadata i Google Maven och Maven Central. Bibliotekens AAR-metadata och `./gradlew :app:checkDebugAarMetadata` användes för att verifiera kompatibilitet med SDK 36. Versionerna finns i [versionskatalogen](gradle/libs.versions.toml).

| Komponent | Använd version | Anmärkning |
| --- | --- | --- |
| Kotlin, AGP, Gradle | 2.5.0, 9.4.1, 9.8.1 | Inbyggt Kotlin-stöd i AGP och KSP |
| Compose BOM | 2026.06.01 | BOM 2026.12.00 drar in UI som kräver SDK 37 |
| Lifecycle Compose | 2.10.0 | 2.11.1 kräver SDK 37 |
| OkHttp och MockWebServer | 5.4.0 | Android-artefakten i 5.5.1 kräver SDK 37 |
| Room 3, SQLCipher | 3.0.3, 4.22.0 | SQLiteDriver |
| kotlinx.serialization, Coroutines | 1.13.0, 1.11.0 | JSON och Flow |
| WorkManager | 2.12.0 | Endast manuell uppdatering |
| AndroidX Security | 1.1.0 | Endast versionspost. Appen använder Keystore direkt och har inget Tink-beroende. |

Kör `./gradlew assembleDebug test lintDebug`. Testerna använder JUnit 5, en lokal MockWebServer och virtuell tid. Robolectric körs via JUnit Vintage och provar tillgänglighetsträdet och Room i minnet. Första körningen behöver internet för att hämta verktyg och testmiljö. Inga riktiga portalkonton behövs.

### TODO för verifiering på plats

- [ ] Bekräfta sökväg, port, fälten `a` och `producttype` samt felmeddelanden i `login.xml` mot den aktuella Sophos- eller Cyberoam-versionen.
- [ ] Prova tappad validering, avbrutet Wi-Fi och återanslutning på riktiga telefoner med Android 13–16. Kontrollera även att bevakningen får SSID i bakgrunden.
- [ ] Prova nät med fördröjda portalsvar och korta avbrott hos internetleverantören. Kontrollera att ett rent avbrott ger noll inloggningsanrop och att en sent bekräftad inloggning registreras en gång.
- [ ] Kontrollera att portalens startsida har en stabil HTTPS-adress, att dolda fält och cookies räcker och att enheten tillåter öppning av formulärvyn. Portaler med JavaScript-krav, samtyckesrutor, flerfaktorsinloggning, CAPTCHA eller externa identitetsleverantörer kräver manuell inloggning.
- [ ] Verifiera att portalen leder det anonyma upptäcktsanropet till rätt sida. Lägg bara till nya mallar efter kontroll med nätägaren och komplettera med ett lokalt testfall.

### Referenser

[Captive Portal Login](https://github.com/komixkat/captive-portal-login) för Sophos och identifiering, [WiFi AutoLogin Pro](https://github.com/tusharcoder13/Wifi-Autologin-Pro) för Compose och status, [WiFi Captive Autologin](https://github.com/lckirkpatrick/Wifi-captive-autologin) för profiler och tillgänglighet samt [HotspotAutoLogin](https://github.com/denizsafak/HotspotAutoLogin) för återinloggning.
