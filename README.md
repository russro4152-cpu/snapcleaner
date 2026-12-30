# Snap İstek Temizleyici (Android / Kotlin)

Snapchat'teki **gönderilmiş arkadaşlık isteklerini** (`Arkadaş Ekle > ⋮ > Son Eklenenler`) önce listenin en altına inip **en eski tarihten başlayarak** temizlemek için hazırlanmış Erişilebilirlik Servisi (`AccessibilityService`) tabanlı Android Studio projesidir.

## Kurulum (Android Studio)

1. ZIP dosyasını bir klasöre çıkart.
2. **Android Studio**'yu aç → **Open** seçeneğiyle `SnapCleanerAndroid` klasörünü seç.
3. Gradle senkronizasyonunun tamamlanmasını bekle (JDK 17 ve Android SDK 35 önerilir).
4. Android telefonunu USB ile bağla (veya emülatör seç) ve **Run (▶)** ile uygulamayı yükle.
   - Doğrudan APK almak için: **Build → Build Bundle(s) / APK(s) → Build APK(s)**.

## Kullanım

1. Telefonda **Snap İstek Temizleyici** uygulamasını aç.
2. **1. Erişilebilirlik İznini Aç** butonuna dokun → *Snap İstek Temizleyici Servisi*'ni etkinleştir.
3. Uygulamaya dönüp **2. En Eskiden Başlat** butonuna dokun.
4. Snapchat'te **Profil → Arkadaş Ekle → Sağ üst 3 nokta (⋮) → Son Eklenenler** ekranını aç.
5. Servis önce listenin sonuna kadar kaydırır, ardından en alttaki (en eski) `"Eklendi"` / `"Added"` butonlarından başlayarak yukarı doğru temizler.
6. İstediğin noktada uygulamaya dönüp **Durdur**'a bas.

## Güvenlik ve Uyarılar

- **Son Eklenenler** ekranında henüz kabul edilmemiş isteklerle birlikte yeni kabul edilmiş arkadaşlar da görünebilir; silme işlemi sırasında ekranı gözle takip etmen önerilir.
- Spam algılayıcısına takılmamak için tıklamalar arasına `1.3–2.3` saniyelik rastgele bekleme eklenmiştir.
- Android 13 ve üzeri cihazlarda Play Store dışından yüklenen uygulamalarda Erişilebilirlik izni kapalı gelirse: *Ayarlar → Uygulamalar → Snap İstek Temizleyici → Sağ üst (⋮) → Kısıtlı ayarlara izin ver* seçeneğini açman gerekir.
