# Kitupp

Basit, sade bir Android e-kitap okuyucu.

## Özellikler
- **Kitaplığım:** Telefondaki PDF, EPUB ve TXT dosyalarını ekle (tek tek veya klasör taratarak). Kapaklar otomatik çıkar, okuma yüzdesi ve kaldığın sayfa kaydedilir.
- **Turuz:** turuz.com'daki kitaplara kategoriye göre göz at, ara, tek dokunuşla indir ve oku. İndirilen kitaplar kitaplığa otomatik eklenir.
- **PDF okuyucu:** Sayfa çevirme (yatay) veya dikey kaydırma, iki parmakla / çift dokunarak yakınlaştırma, gece modu, sayfaya git, kenarlara dokunarak sayfa çevirme.
- **EPUB / TXT okuyucu:** Yazı boyutu, Açık / Sepya / Koyu tema, içindekiler, kaldığın yeri hatırlama.
- Dosya yöneticisinden "Birlikte aç → Kitupp" desteği.

## Derleme
Her `main` push'unda GitHub Actions APK'yı derler ve **Releases** kısmına `Kitupp.apk` olarak koyar.

İmza: Secrets'ta `KS_B64` (keystore'un base64 hali) ve `KS_PASS` varsa onlar kullanılır; yoksa repodaki `app/kitupp.jks` kullanılır. Böylece her yeni sürüm eskisinin üstüne kurulur.
