# Contributing to WhiteGame

Thanks for helping. Bug reports, translations, catalog entries and code are all
welcome.

## Report a bug or ask for a feature

Use the [issue forms](https://github.com/WhiteDNS/whitegame/issues/new/choose).
For bugs, include the app version (**Settings › App version**), your platform and
the event log (**Settings › Log › Copy log**). Remove private keys, tokens and
server addresses before you paste anything.

Security problems go through the [security policy](SECURITY.md), not public issues.

## Set up

- JDK 17
- Android SDK 34 (for the app)
- Python 3.10+ (for the provisioning server)

```bash
./gradlew testDebugUnitTest assembleDebug lintDebug   # Android
./gradlew -p desktop test                             # Desktop
python3 -m unittest discover -s server/tests -v       # Server
```

Use `gradlew.bat` on Windows. More detail is in the [technical docs](README-technical.md).

## Make a change

1. Fork the repository and branch from `main`.
2. Keep the change focused. Match the style of the code around it.
3. Add or update a test for any change in behaviour.
4. Every user-facing string needs a Persian translation in
   `app/src/main/java/com/whitegame/app/i18n/`. `TranslationCoverageTest` fails
   the build when one is missing.
5. Run the tests above, then open a pull request against `main`.

The pipeline runs every test on Android, Windows and Ubuntu for each pull
request. Do not change version numbers: the pipeline picks the next version and
publishes the release after the merge.

## Catalogs

Game and DNS catalogs live in [`app/src/main/assets`](app/src/main/assets).
Add a game with its publisher's real HTTPS endpoints, and a resolver only when
it is publicly documented.

## Never commit

- Keystores, `signing.properties` or any private key
- Real tunnel configs, enrollment tokens or server credentials
