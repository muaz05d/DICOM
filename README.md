# DICOM Dönüştürücü

.dcm (DICOM) dosyalarını PNG / JPG'ye çeviren Android uygulaması.

## Özellikler
- Tek dosya veya toplu dönüştürme, PNG / JPG çıktı, JPG kalite ayarı
- Çok kareli (multi-frame) DICOM için kare seçici, parlaklık/kontrast, negatif
- **Galeri sekmesi:** dönüştürülen görüntüler (Pictures/DicomConverter) uygulamanın içinde listelenir; dokununca tam ekran açılır, yana kaydırarak gezilir, iki parmak / çift dokunuşla yakınlaştırılır
- **Seçerek silme + Çöp Kutusu:** Galeri'de bir görüntüye basılı tutunca seçim modu açılır; seçilenler çöp kutusuna taşınır. Çöp Kutusu sekmesinden geri yüklenebilir, kalıcı silinebilir veya tamamen boşaltılabilir. Çöpteki öğeler 30 gün sonra kendiliğinden kalıcı silinir.
- **Güncelle butonu** (sağ üst): GitHub'daki son sürümü kontrol eder, APK'yı indirir ve kurulum ekranını açar

## Güncelleme nasıl çalışır?
Her `main` push'unda GitHub Actions APK'yı derler ve `build-<numara>` etiketiyle bir **Release** yayınlar.
Uygulamadaki buton `releases/latest` bilgisini okur; yayındaki numara yüklü sürümden büyükse indirip kurar.

Notlar:
- Güncelleme kontrolü kimlik doğrulaması kullanmaz, bu yüzden **depo herkese açık (public)** olmalıdır. Depo özelse buton "sürüm bulunamadı" der.
- Tüm sürümler `app/debug.keystore` ile imzalanır; telefon aynı imzayı gördüğü için üzerine güncelleme yapabilir. Bu anahtarı değiştirme.
- İlk güncellemede Android "bu kaynaktan yüklemeye izin ver" ayarını isteyebilir.
