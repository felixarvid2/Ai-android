# Stegvis för Android

Svensk prototyp för egen telefon med Android 11 eller senare. Stegvis öppnar appar, utför sökningar och kan navigera i tillgängliga gränssnitt under ett uppdrag. Du ser den aktiva appen och kan avbryta med den röda knappen.

## Kom igång

1. Hämta den signerade APK-filen från [senaste releasen](https://github.com/felixarvid2/Ai-android/releases/latest) och installera den på din egen testtelefon. Har du testbygget 0.1.0 måste det avinstalleras först eftersom signeringsnyckeln är ny. Då försvinner lokalt sparade nycklar, inställningar och loggar.
2. Öppna **Inställningar → Continue with ChatGPT**. Logga in i webbläsaren hos OpenAI och godkänn att Stegvis använder din ChatGPT-plan. När webbläsaren ber dig återgå till Stegvis, gå tillbaka till appen. Du behöver ingen API-nyckel om kontot får använda planen. Alternativt kan du ange en egen API-nyckel för OpenAI, Claude eller DeepSeek under **Alternativ med API-nyckel** och trycka på **Spara och använd**.
3. Öppna **Appar**. I begränsat läge tillåter du appar en i taget. I fritt läge är vanliga startbara appar tillåtna, även nya. Kontrollera listan och spärra sådant du vill hålla privat. Egna spärrar gäller i båda lägena.
4. Läs informationen under **Aktivera tillgänglighet**. Android ger en aktiverad tjänst långtgående teknisk åtkomst till telefonen. Aktivera bara tjänsten om du litar på bygget. På Android 13 och senare kan Android begränsa åtkomst för appar som installerats manuellt. Läs [Googles information](https://support.google.com/android/answer/12623953?hl=sv) och följ enhetens regler.
5. Tillåt YouTube. Prova **Sök efter norrsken i Abisko på YouTube**. Kontrollera appnamn och paket i förhandsgranskningen innan du startar. För flera appar, skriv deras namn eller välj dem med **+** på appsidan. Exempelvis **Öppna YouTube och öppna sedan Spotify**.
6. Följ uppdraget på den upplåsta telefonen. Vid en okänd knapp kan Stegvis be dig bekräfta ett enskilt tryck. Tryck bara om du känner igen knappen och vad den gör. **Stoppa** avslutar uppdraget. Utför själv inloggning, betalning och sändning av meddelanden. Starta ett nytt uppdrag om du vill fortsätta.
7. Stäng av tjänsten i Android när du är klar. Du kan radera nycklar under Inställningar och rensa den lokala loggen under Logg.

## Använda ChatGPT

Stegvis använder [OpenAI:s officiella inloggning för lokala appar](https://developers.openai.com/siwc/token-sharing-open-source/). Du kan behöva godkänna åtkomst i en arbetsyta. Kontot, regionen och OpenAI:s aktuella villkor avgör tillgängligheten. Modellerna hämtas från kontot. Stegvis väljer den första tillgängliga modellen vid anslutning. Under **Inställningar** kan du hämta modeller igen, välja modell, lägga till ett annat konto och logga ut.

- [Hantera användning i ChatGPT](https://chatgpt.com/settings/usage). Uppdrag använder planens tillgängliga användning eller krediter. Vid nekad åtkomst eller nådd gräns stoppas uppdraget. Appen växlar aldrig automatiskt till separat debiterad API-användning.
- Din webbläsare återvänder till en tillfällig lokal adress på telefonen. Håll Stegvis igång under inloggningen. Om webbläsaren visar ett anslutningsfel, avbryt i appen och starta om inloggningen. Dela aldrig webbadressen från inloggningen.
- Stegvis får inga lösenord eller tidigare ChatGPT-konversationer. Inloggningen använder OAuth med PKCE, lokal kontroll av ID-token och krypterad lagring. Efter utloggning sparas kontoidentifierare och e-post för att kunna logga in igen. Om återkallelsen misslyckas kan du koppla bort appen i ChatGPT.
- ChatGPT och inloggningssymbolen tillhör OpenAI. Stegvis är ett självständigt projekt.

## Data och begränsningar

- Din instruktion, valda appnamn och paket, synlig text och tillgängliga åtgärder skickas direkt via HTTPS till vald leverantör. Inga skärmbilder, ljudinspelningar eller fullständiga applistor skickas. Även synlig text kan vara privat. Använd inte uppdragen för känsligt material.
- Nycklar och kontouppgifter krypteras lokalt med AES-GCM och en nyckel i Android Keystore. Loggen innehåller upp till 60 tidsstämplade statusrader. Konversationen sparas inte på disk av Stegvis. Leverantörens datavillkor gäller för API-anrop.
- Kända banker, legitimation, betalappar, lösenordshanterare, säkerhetsinställningar och liknande spärras lokalt. Paketlistan i `app/src/main/assets/protected-packages.txt` uppdateras genom ett nytt bygge. Appnamn och skärmtext kontrolleras också. Klassificeringen är ofullständig och kan både missa appar och stoppa ofarliga vyer. Behåll begränsat läge för starkast avgränsning.
- I fritt läge väljer du fortfarande vilka appar uppdraget gäller. Oväntade appbyten avbryter. Stegvis kan inte hindra en annan app från att själv öppna t.ex. BankID, men ska då avsluta uppdraget utan att dela innehållet.
- Stegvis använder Android Intents och tillgängliga kontroller. Textinmatning begränsas till igenkända sökfält med text ur din instruktion. Knappar utan läsbar etikett och appar som saknar ett tillgängligt gränssnitt kan inte alltid hanteras. Modellen kan bedöma resultat fel. Högst 20 steg eller tre minuter per uppdrag. Ett stopp kan inte återkalla ett redan utfört tryck eller en redan överförd förfrågan.
- Avsedd för lokal testning. Läs [Google Plays regler om automatisering](https://support.google.com/googleplay/android-developer/answer/10964491) innan eventuell distribution. En generell autonom assistent omfattas av begränsningar på Google Play.

## Bygg och testa

Använd JDK 17, Android SDK Platform 35, Build Tools 35.0.0 och Platform Tools. Öppna katalogen i Android Studio eller ange `ANDROID_HOME` och kör följande i projektroten.

```sh
./gradlew assembleDebug testDebugUnitTest lintDebug
```

APK-filen skapas i `app/build/outputs/apk/debug/app-debug.apk`. Gradle hämtar beroenden och Robolectric hämtar sin Android-miljö första gången. Testerna använder inga riktiga API-nycklar.

För ett eget releasebygge kör du `./gradlew assembleRelease` och signerar den osignerade APK-filen med din egen nyckel via Android Studio eller Androids `apksigner`. Publicera aldrig nyckelfiler eller lösenord.

### Kontroll på telefon före vardagsanvändning

- Kontrollera inloggning, avbruten inloggning, val av modell och utloggning med ditt eget konto. Bekräfta att webbläsaren öppnar auth.openai.com innan du loggar in.

- Kontrollera att en spärrad app saknar startmöjlighet i båda lägena.
- Kör YouTube-exemplet med ofarliga testdata och jämför visat resultat med loggen. Växla mellan två tillåtna appar i samma uppdrag.
- Byt manuellt till en spärrad, ofarlig testapp under ett AI-anrop. Kontrollera att uppdraget avbryts och att inga nya steg utförs.
- Prova att låsa skärmen, stänga av tjänsten, bryta nätverket och trycka på Stoppa under ett pågående anrop. Kontrollera att uppdraget inte återupptas av sig självt.

## Publicera en signerad APK

GitHub Actions publicerar redan signerade filer. Signeringsnyckeln stannar hos den som bygger appen.

1. Skapa versionstaggen `vX.Y.Z` för den testade källkoden. Lägg `Stegvis-X.Y.Z.apk` i grenen `downloads` och notera hela commit-id:t och APK-filens SHA-256.
2. Skapa `docs/releases/vX.Y.Z.md` enligt [exemplet för v0.2.0](docs/releases/v0.2.0.md). Första raden innehåller `<!-- apk COMMIT SHA256 -->`. Uppdatera länkarna och skriv releasetexten på följande rader.
3. Slå ihop en version åt gången till `main`. Flödet kontrollerar Android-signaturen, paketnamnet, versionen och filens kontrollsumma. Det bifogar APK-filen och en SHA-256-fil till den taggade releasen och verifierar GitHubs kontrollsummor. Det kan även startas manuellt från `main` med en befintlig tagg.

En bilaga med avvikande innehåll stoppar flödet. Publicera ändrade byggen med ett nytt versionsnummer.
