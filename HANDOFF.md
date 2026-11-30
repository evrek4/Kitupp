# Varak – Devir Notu

_30 Kasım 2026 · güncel derleme için Releases sayfasına bakın_

## 1. Proje nedir?
**Varak**, sade bir Android e-kitap okuyucusu (eski adı Kitupp). Telefondaki PDF, EPUB ve TXT dosyalarını okur. Internet Archive ve Project Gutenberg'den ücretsiz kitap arar ve indirir. Not alma, dipnot penceresi, kitap paylaşma ve 13 dilde arayüz özellikleri var.

- **Repo:** https://github.com/evrek4/Kitupp
- **Sabit APK linki:** https://github.com/evrek4/Kitupp/releases/latest/download/Varak.apk
- **Yayıncı (Play'deki geliştirici adı):** Hare Labs. Hesap şu an kişisel; satış planı ciddileşirse yazılım için ayrı bir limited şirket kurulup uygulamalar resmi devir işlemiyle o şirketin hesabına aktarılacak (63 Mühendislik kullanılmayacak).
- **Durum:** Bütün özellikler çalışıyor; uygulama Play Store'a yüklenmeye hazır.

## 2. Teknik özet
- Native Android, Kotlin; tek modül `app`. Compose yok, klasik View ve XML layout kullanılıyor.
- **Sürümler:** AGP 8.9.3, Kotlin 2.0.20, Gradle 8.11.1. compileSdk/targetSdk 36, minSdk 26, Java 17.
- **Bağımlılıklar:** OkHttp 4.12 (DNS-over-HTTPS ile), Conscrypt, jsoup, Coil 2, Material 1.12, ViewPager2, coroutines.
- **applicationId `com.evrek.kitupp`:** Bilerek değiştirilmedi. Değişirse kullanıcıların telefondaki kitapları ve notları kaybolur, ayrıca Play'de bir kez yayınlanınca bu kimlik kalıcı olur. **Değiştirmeyin.**
- Kaynak dosyaları `app/src/main/java/com/evrek/kitupp/` klasöründe, toplam ~4.500 satır.

| Dosya | Görevi |
|---|---|
| `Library.kt` | `App` sınıfı, kitaplık deposu (JSON), Prefs, `t()` çeviri yardımcısı, `fitSystemBars()` |
| `MainActivity.kt` | Alt menü: Kitaplığım / Turuz (gizli) / Keşfet / Notlar |
| `LibraryFragment.kt` | "Kitaplarım" ve "Kaydedilenler" sekmeleri; uzun basınca Oku, Paylaş, Notlar, Kaldır |
| `TextReaderActivity.kt` + `Epub.kt` + `Footnotes.kt` | EPUB/TXT okuyucu. EPUB tek bir HTML'de birleştirilir, kesintisiz okunur. Dipnotlar WebView içinde açılır pencereyle gösterilir. |
| `PdfReaderActivity.kt` + `Views.kt` | PdfRenderer ile PDF okuyucu, yakınlaştırma |
| `Notes.kt` | Not deposu, Notlar ekranı ve NotesActivity |
| `Saved.kt` | İndirmeden kaydedilen kitaplar, Hakkında penceresi |
| `Archive.kt`, `ArchiveFragment.kt` | Internet Archive araması (advancedsearch ve metadata API'leri) |
| `Gutenberg.kt` | Gutendex araması ve Keşfet'teki sekme yapısı |
| `Langs.kt` | Dil filtresi çipleri (tüm ISO dilleri) |
| `Net.kt` | OkHttp istemcisi, DNS-over-HTTPS, TLS parçalama, Turuz aktarıcı modları |
| `Turuz.kt`, `TuruzFragment.kt` | Turuz.com (kişisel kullanım, bkz. madde 5) |
| `Covers.kt` | Kapak çıkarma |

## 3. Derleme ve yayın
- **Her derlemede:** `main`'e yapılan her push, GitHub Actions'ta `.github/workflows/android.yml`'yi çalıştırır. `assembleRelease` ve `bundleRelease` derlenir ve `build-N` adlı sürüme **`Varak.apk`** ile **`Varak.aab`** eklenir (make_latest).
- **Sürüm numarası:** versionCode = `GITHUB_RUN_NUMBER`, yani her derlemede kendiliğinden artar.
- **`worker/**` değişiklikleri** APK derlemesini tetiklemez. Bunları ayrı `worker.yml` yükler; o da yalnızca `CLOUDFLARE_API_TOKEN` secret'ı varsa çalışır.
- **İmza:** Secrets'ta `KS_B64` ve `KS_PASS` varsa onlar kullanılır, yoksa repodaki `app/kitupp.jks` kullanılır (alias `kitupp`).
  - ⚠️ Repodaki anahtar herkese açık. Play'e yüklemeden önce gizli bir yükleme anahtarı oluşturup bu iki secret'a koymak daha güvenli olur. Play App Signing açık olacağı için bu anahtar yalnızca **yükleme anahtarı** olarak kullanılır.
  - Play'den kurulan sürüm Google'ın anahtarıyla imzalanır, bu yüzden GitHub APK'sının üstüne güncellenmez.
- **Yerel derleme:** Android SDK ile `gradle assembleRelease`.

## 4. Play Store'a yükleme (yapılacak)
Gereken her şey `store/` klasöründe:
- `LISTING.md`: TR ve EN kısa/uzun açıklama, kategori, Veri Güvenliği formu cevapları, içerik derecelendirmesi notları
- `icon-512.png` (kaynağı `icon.svg`), `feature-1024x500.png` (kaynağı `feature.svg`)
- **Gizlilik politikası linki:** https://github.com/evrek4/Kitupp/blob/main/PRIVACY.md

Adımlar:
1. Play Console'da geliştirici adını **Hare Labs** yapın. Sonra yeni uygulama oluşturun; ad **Varak**, ücretsiz.
2. Son sürümdeki `Varak.aab`'yi yükleyin.
3. Mağaza metinlerini ve görselleri `LISTING.md`'den doldurun.
4. **Eksik:** En az 2 telefon ekran görüntüsü (kitaplık ve okuma ekranı).
5. Hesap yeni bir kişisel geliştirici hesabıysa, Google yayından önce kapalı test isteyebilir (yaklaşık 12 test kullanıcısı ve 14 gün).

## 5. Önemli kural: Turuz yalnızca kişisel
- Turuz.com telif durumu belirsiz bir kaynak. Bu yüzden **herkese açık sürümde gizli** tutuluyor; Keşfet bölümü yalnızca yasal kaynakları (Internet Archive ve Gutenberg) gösteriyor.
- **Açma yolu:** Hakkında penceresinde sürüm satırına uzun basılır, açılan pencerede Google Apps Script aktarıcı adresi girilir. Adres `gas_url` ve `turuz_on` prefs anahtarlarına kaydedilir. Bu pencere bilerek Türkçe bırakıldı.
- **Apps Script URL'si repoya, koda ya da APK'ya ASLA yazılmamalı.** Son derlemede dex içinde 0 eşleşme olduğu doğrulandı.
- **Turuz neden doğrudan açılmıyor:** Turuz, Cloudflare Worker'ı da 403 ile engelliyor. HTML sayfaları Google Translate proxy'si (`turuz-com.translate.goog`) üzerinden, dosyalar Apps Script aktarıcısı üzerinden geliyor. Ayrıntılar `Net.kt` → `TuruzHeaders` içinde.
- `worker/`: Cloudflare Worker kodu (`kitupp.mehmetbacar.workers.dev`, şu an Turuz'a karşı işe yaramıyor) ve `apps-script.gs`.

## 6. Çok dillilik
- **Varsayılan dil İngilizce:** `res/values/strings.xml` (119 anahtar).
- **Çeviriler:** `tools/i18n/translations.py` içinde duruyor. `python3 tools/i18n/translations.py` komutu `values-tr, ku, ar, fa, az, ru, de, fr, es, pt, in, zh` klasörlerini üretir.
- **Yeni metin eklerken:** Önce `values/strings.xml`'e, sonra `translations.py`'ye aynı sırayla ekleyin ve betiği çalıştırın. Kodda `t(R.string.x)` kullanın.
- Çevirileri anadili o dil olan biri henüz kontrol etmedi.

## 7. Bilinen konular ve yapılacaklar
- [ ] **Ekran kenarları:** Android 16 hedefi nedeniyle uygulama kenardan kenara çiziliyor. Dört ekranda kök görünüme `fitSystemBars()` ile dolgu veriliyor. Bu gerçek telefonda görsel olarak test edilmedi; durum çubuğu ve alt çubuk taşması olup olmadığına bakılmalı.
- [ ] Play ekran görüntüleri.
- [ ] Gizli yükleme anahtarı (madde 3).
- [ ] Eski GitHub sürümleri (build-1…17, Kitupp.apk adıyla) silinebilir.
- [ ] Kullanıcı, kişisel Apps Script'i yeniden yayınlayıp yeni adresi uygulamaya girmeli; eski adres sohbette paylaşıldı.
- **Vikikaynak eklenemedi:** ws-export'ta bot koruması var.

## 8. Kurallar
- Commit mesajları Türkçe.
- Kitap verileri yalnızca cihazda kalır; analiz, reklam veya takip kütüphanesi eklenmez (PRIVACY.md buna göre yazıldı).
- Ayarlar `Prefs`'te: `text_theme`, `text_size`, `pdf_night`, `pdf_vertical`, `sort`, `volume_paging`, `worker_url`, `gas_url`, `turuz_on`.
