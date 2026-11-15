# Wsparcie dla kamer DJI Osmo Action w projekcie Kamerad

Niniejszy dokument stanowi kompletne podsumowanie prac nad dodaniem obsługi kamer **DJI Osmo Action** (testowane na **DJI Osmo Action 4**) do rozszerzenia **Kamerad** na licznik **Hammerhead Karoo 3**. Jest to punkt startowy dla kolejnych sesji rozwojowych.

---

## 1. O projekcie i celach

* **Aplikacja źródłowa:** [Kamerad](https://github.com/tellioglu/kamerad) – minimalistyczne rozszerzenie dla Hammerhead Karoo umożliwiające sterowanie kamerami akcji z poziomu pól danych (kafelków na ekranie komputera rowerowego: *Record*, *Battery*, *On/Off*).
* **Problem:** Kamerad powstał wyłącznie pod protokół **Open GoPro BLE** (kamery HERO 8–13). Społeczność rowerowa masowo korzysta z kamer DJI Osmo Action (ze względu na dłuższy czas pracy na baterii, magnetyczny montaż i brak przegrzewania), ale brakowało dla nich dedykowanego rozszerzenia.
* **Cel:** Dodanie pełnej natywnej obsługi kamer DJI Osmo Action (Action 3, 4, 5 Pro) obok dotychczasowego wsparcia dla GoPro.

---

## 2. Konfiguracja środowiska deweloperskiego

* **System & IDE:** macOS, IntelliJ IDEA (lub Android Studio).
* **Java:** JDK 17.
* **Android SDK:**
  * Compile & Target SDK: **API 34** (Android 14.0 *UpsideDownCake*).
  * Build-Tools & Platform-Tools (`adb`).
* **Kluczowy plik konfiguracyjny (lokalny):** [local.properties](file:///Users/krzysztoffraczek/IdeaProjects/kamerad/local.properties)
  ```properties
  sdk.dir=/Users/krzysztoffraczek/Library/Android/sdk
  ```
* **Hammerhead Karoo 3:**
  1. Włączony tryb deweloperski (*Settings → About → 7x tapnięcie w Build number*).
  2. Włączone debugowanie USB (*Settings → Developer options → USB debugging*).
  3. Autoryzacja klucza RSA komputera na ekranie Karoo (*Always allow from this computer*).
* **Polecenia budowania i wdrażania:**
  ```bash
  ./gradlew assembleDebug   # kompilacja pliku APK
  ./gradlew installDebug    # kompilacja i automatyczna instalacja przez ADB na Karoo
  ```

---

## 3. Stan repozytorium i Git

* **Branch roboczy:** `dji-support` (odgałęziony od `main`).
* **Dotychczasowe commity:**
  1. `a39f1f4`: `feat: add DJI camera discovery to BLE scanner` – zdjęcie sztywnego filtra GoPro ze skanera BLE, wykrywanie serwisu `0xFFF0` i nazw *Action/Osmo/DJI*.
  2. `e1050a6`: `feat: implement DJI pairing bypass and initial GATT handshake` – ominięcie systemowego bondingu Androida dla DJI, obsługa sesji GATT i wysłanie handshake'u `[0x01, 0x00]` na `0xFFF4`.

---

## 4. Problemy napotkane, błędy i ich rozwiązania

### Problem 1: Brak lokalizacji Android SDK przy pierwszym budowaniu
* **Objaw:** Błąd `SDK location not found. Define a valid SDK location with an ANDROID_HOME environment variable or by setting the sdk.dir path...`.
* **Rozwiązanie:** Utworzenie pliku `local.properties` ze ścieżką `sdk.dir=/Users/krzysztoffraczek/Library/Android/sdk`.

### Problem 2: Skaner BLE ignorował kamery DJI
* **Objaw:** Po kliknięciu *Search for cameras* lista była pusta mimo włączonego trybu parowania na Action 4.
* **Co było źle:** Oryginalny kod w [GoProBle.kt](file:///Users/krzysztoffraczek/IdeaProjects/kamerad/app/src/main/kotlin/at/tellioglu/kamerad/gopro/GoProBle.kt) miał sprzętowy filtr `ScanFilter.Builder().setServiceUuid(GoProUuids.ADVERTISED_SERVICE).build()`, który odrzucał wszystko poza UUID GoPro (`0xFEA6`).
* **Poprawka:** Uruchomienie skanera bez restrykcyjnego filtra sprzętowego i filtrowanie po stronie Kotlina w `onScanResult`:
  - urządzenia rozgłaszające UUID serwisu `0xFFF0`,
  - urządzenia z nazwą zawierającą *Action*, *Osmo* lub *DJI*.

### Problem 3: Błąd "Pairing with DJI... -> Pairing failed" (Kluczowa lekcja!)
* **Objaw:** Karoo znalazło kamerę Action 4, ale kliknięcie kończyło się komunikatem błędu.
* **Co zrobiono źle:** W [MainScreen.kt](file:///Users/krzysztoffraczek/IdeaProjects/kamerad/app/src/main/kotlin/at/tellioglu/kamerad/screens/MainScreen.kt) wywoływana była funkcja `bondWithCamera()`, która inicjowała systemowy bonding Androida (`device.createBond()`).
* **Dlaczego to nie działało z DJI:** GoPro wymaga systemowego parowania Androida z kodem PIN. **DJI Osmo Action odrzuca systemowy bonding OS (`createBond()`)** – zgłasza `BOND_NONE`, co powodowało wyjątek `IOException("Pairing failed")`.
* **Jak działa parowanie w DJI:**
  1. DJI paruje się w warstwie aplikacji (GATT), a nie w systemie Android.
  2. Dla `CameraBrand.DJI` pomijamy `device.createBond()`.
  3. Karoo łączy się bezpośrednio przez `device.connectGatt()`.
  4. Włącza powiadomienia na charakterystyce `0xFFF4`.
  5. Wysyła bajty inicjalizujące handshake: `[0x01, 0x00]` na charakterystykę `0xFFF4`.
* **Wynik:** Kamera DJI Action 4 natychmiast zaakceptowała połączenie, a Karoo nawiązało stabilną sesję BLE!

---

## 5. Dlaczego nie użyliśmy zewnętrznej biblioteki z GitHuba?

* Istniejące otwartoźródłowe projekty inżynierii wstecznej DJI (`datagutt/node-osmo`, `yigitkonur/lib-osmo-ble`, `djictl`, `osmosis`) są napisane w **TypeScript/Node.js**, **Go** lub **Pythonie**.
* W ekosystemie Androida/Javy/Kotlina **nie istnieje żadna gotowa biblioteka na Maven**.
* Oficjalne **DJI Mobile SDK (MSDK)** to ogromny pakiet (setki megabajtów) pod drony, wymagający kluczy API, rejestracji online i nieobsługujący kamer Action przez lekki BLE.
* **Podejście Kamerad:** Całość potrzebnej logiki sterowania to zaledwie ~60–80 linii czystego kodu w Kotlinie (tworzenie ramek DUML z CRC16, wysłanie komendy Record, parsowanie bajtów baterii). Implementujemy to natywnie, zachowując zerowy narzut pamięciowy na Karoo.

---

## 6. Architektura protokołu DJI BLE (Ściąga techniczna)

### UUID Serwisów i Charakterystyk
* **GATT Service:** `0000fff0-0000-1000-8000-00805f9b34fb` (`0xFFF0`)
* **Telemetria / Handshake (Notify / Write):** `0000fff4-0000-1000-8000-00805f9b34fb` (`0xFFF4`)
  - Wysłanie `[0x01, 0x00]` inicjuje parowanie / handshake pilota.
  - Na tę charakterystykę przychodzą asynchroniczne powiadomienia telemetryczne (stan nagrywania, bateria).
* **Zapis Komend DUML (Write Without Response):** `0000fff5-0000-1000-8000-00805f9b34fb` (`0xFFF5`)
  - **Ważne:** Zapis do charakterystyki `0xFFF3` jest ignorowany przez firmware kamery. Pakiety komend muszą być wysyłane na **`0xFFF5`** z typem `WRITE_TYPE_NO_RESPONSE`.

### Struktura ramki DUML (Device Ubiquitous Mobile Link)
```text
[0x55] [len_lo] [ver<<2 | len_hi] [crc8] [target:2B LE] [id:2B BE] [type:3B] [payload:N] [crc16:2B LE]
```
* `0x55` – bajt magiczny.
* Długość i wersja (nagłówek zabezpieczony CRC8).
* Identyfikatory i typ komendy (`cmdSet`, `cmdId`).
* Payload danych.
* Suma kontrolna CRC16 (wielomian `0x1021` / standard CCITT-FALSE).

### Komenda nagrywania (Record Shutter)
* **Command Set (`CmdSet`):** `0x1D` (Camera / Recording Subsystem)
* **Command ID (`CmdID`):** `0x03` (Record Control)
* **Payload:**
  * `0x00`: Start nagrywania (Record ON)
  * `0x01`: Stop nagrywania (Record OFF)

---

## 7. Zmodyfikowane i dodane pliki w projekcie

1. [app/src/main/kotlin/at/tellioglu/kamerad/dji/DjiProtocol.kt](file:///Users/krzysztoffraczek/IdeaProjects/kamerad/app/src/main/kotlin/at/tellioglu/kamerad/dji/DjiProtocol.kt) (NOWY)
   * Zawiera definicje UUID (`DjiUuids`) oraz komendę parowania `PAIR_TRIGGER`.
2. [app/src/main/kotlin/at/tellioglu/kamerad/gopro/GoProBle.kt](file:///Users/krzysztoffraczek/IdeaProjects/kamerad/app/src/main/kotlin/at/tellioglu/kamerad/gopro/GoProBle.kt)
   * Dodano `CameraBrand` (`GOPRO`, `DJI`).
   * Rozszerzono `scanForCameras()` o detekcję kamer DJI.
   * Rozszerzono metodę `write()` o parametr `writeType` (`WRITE_TYPE_DEFAULT` / `WRITE_TYPE_NO_RESPONSE`).
3. [app/src/main/kotlin/at/tellioglu/kamerad/gopro/GoProController.kt](file:///Users/krzysztoffraczek/IdeaProjects/kamerad/app/src/main/kotlin/at/tellioglu/kamerad/gopro/GoProController.kt)
   * Rozszerzono `PairedCamera` o pole `brand: CameraBrand` i zapis do `SharedPreferences`.
   * Dodano metody `connectDjiLoop()` i `runDjiSession()` realizujące nawiązanie połączenia GATT, subskrypcję `0xFFF4`, wysłanie `[0x01, 0x00]` i nasłuchiwanie notyfikacji.
4. [app/src/main/kotlin/at/tellioglu/kamerad/screens/MainScreen.kt](file:///Users/krzysztoffraczek/IdeaProjects/kamerad/app/src/main/kotlin/at/tellioglu/kamerad/screens/MainScreen.kt)
   * Ominięto wywołanie `bondWithCamera()` dla kamer DJI.
   * Zaktualizowano instrukcję parowania na ekranie o krok dla DJI (*Settings → Wireless Connection → Bluetooth Remote Controller*).
   * Dodano etykietę marki przy znalezionych urządzeniach.

---

## 8. Zadania na kolejną sesję (Roadmap)

1. **Implementacja generatora ramek DUML i CRC16:**
   * Napisanie w `DjiProtocol.kt` funkcji pomocniczych liczących CRC8 i CRC16.
   * Utworzenie funkcji `buildDumlPacket(cmdSet, cmdId, payload): ByteArray`.
2. **Implementacja akcji Start / Stop nagrywania:**
   * Wysłanie ramki nagrywania na `DjiUuids.COMMAND_WRITE` (`0xFFF5`) po naciśnięciu kafelka *Record* lub przycisku na Karoo.
3. **Parsowanie telemetrii z notyfikacji `0xFFF4`:**
   * Odczyt stanu nagrywania (czy kamera aktualnie rejestruje wideo).
   * Odczyt poziomu naładowania baterii (wartość `%`) i aktualizacja `CameraState.Connected(batteryPercent = ...)`.
4. **Refaktoryzacja architektury (`CameraController`):**
   * Wyodrębnienie wspólnego interfejsu kamery, aby kafelki Karoo ([ButtonTile.kt](file:///Users/krzysztoffraczek/IdeaProjects/kamerad/app/src/main/kotlin/at/tellioglu/kamerad/extension/ButtonTile.kt), [TileTapReceiver.kt](file:///Users/krzysztoffraczek/IdeaProjects/kamerad/app/src/main/kotlin/at/tellioglu/kamerad/extension/TileTapReceiver.kt)) komunikowały się z kamerą niezależnie od tego, czy sparowano GoPro czy DJI.
