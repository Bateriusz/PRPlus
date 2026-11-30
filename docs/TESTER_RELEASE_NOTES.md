# PRPlus 0.1.0-tester.1

**Kandydat do testu właścicielskiego. Nie jest wydaniem publicznym i nie należy go dalej udostępniać.** PRPlus jest niezależną, nieoficjalną aplikacją, niezwiązaną z Polskim Radiem.

- Wyszukuje lokalnie zindeksowane audycje ze wszystkich widocznych stacji. Można dodać nieujęty w wykazie program przez potwierdzony link do publicznej strony audycji.
- Odtwarza dostępne archiwalne MP3 bezpośrednio z publicznego źródła po wybraniu „Odtwórz”. Obsługa szukania pozycji zależy od odpowiedzi źródła. Brak internetu nie przeszkadza w przeglądaniu lokalnego indeksu, ale uniemożliwia słuchanie bez połączenia.
- Ulubione, historia i pozycja wznowienia zostają na tym urządzeniu; można je usuwać w aplikacji. Bez kont, reklam, telemetryki i trwałych kopii nagrań.
- Oryginalne grafiki Wiernika i Strefy Dread oraz pozostałe grafiki generowane przez aplikację nie wymagają połączenia internetowego. Nie są to zdjęcia ani logotypy Polskiego Radia.

**Android 8.0 (API 26) lub nowszy.** Pakiet to `pl.prplus.archive.candidate`, osobny od wersji z Android Studio. Dane obu wersji są odseparowane. Pakiet nie używa podpisu produkcyjnego; dokładną rewizję, wersję, odcisk certyfikatu i sumę APK podaje załączony `provenance.json`. Porównaj je z informacją otrzymaną prywatnie od osoby dostarczającej plik.

## Instalacja w Windows / PowerShell

Połącz **jeden** wskazany telefon przez USB, włącz debugowanie USB na czas próby i zaakceptuj połączenie na telefonie. SDK powinien zawierać Platform Tools i Build Tools 35.0.0. Jeżeli emulator też działa, `-d` wybiera telefon USB (nie używaj go przy więcej niż jednym podłączonym telefonie). Otwórz PowerShell w katalogu z prywatnym pakietem:

```powershell
$apk = @(Get-ChildItem -File -Filter 'PRPlus-0.1.0-tester.1-*.apk')
if ($apk.Count -ne 1) { throw 'Oczekiwano dokładnie jednego pliku APK kandydata.' }
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
Get-FileHash $apk[0].FullName -Algorithm SHA256
& "$env:ANDROID_HOME\build-tools\35.0.0\apksigner.bat" verify --print-certs $apk[0].FullName
if ($LASTEXITCODE -ne 0) { throw 'Podpis APK nie przeszedł weryfikacji.' }
& $adb devices -l
```

Porównaj **oba** wydrukowane SHA-256 (APK i certyfikat) z prywatną wiadomością, zanim wykonasz instalację. Następnie:

```powershell
& $adb -d install -r $apk[0].FullName
if ($LASTEXITCODE -ne 0) { throw 'Nie zainstalowano kandydata.' }
& $adb -d shell am start -W -n 'pl.prplus.archive.candidate/pl.prplus.archive.MainActivity'
```

Po instalacji ikona nazywa się „PRPlus (wersja testowa)”. Przy błędzie innego podpisu lub próbie obniżenia wersji **nie usuwaj aplikacji ani danych i nie wymuszaj instalacji**. Zapisz błąd i poproś o pakiet z właściwą wersją/podpisem. Możesz wyłączyć debugowanie USB po teście. Szczegółowa lista prób jest w `DEVICE-ACCEPTANCE.md`.

## Znane ograniczenia

Stan „częściowy” jest oczekiwany dla całego żywego katalogu. Oficjalny spis pomija niektóre serie, a wpis w katalogu nie gwarantuje działającego MP3. Rozpocznij od linku i testuj próbki tylko w ramach uprawnionego dostępu. Nie powielaj ani nie dołączaj nagrań do raportu. Niezweryfikowane prawo do dystrybucji publicznej, zmiany dostępności źródeł i wynik testów na telefonie pozostają osobnymi kwestiami.
