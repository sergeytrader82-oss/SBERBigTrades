SBER BigTrades — комплект иконок Android

1. В GitHub откройте:
   app/src/main/res/

2. Загрузите содержимое папки res из этого архива в существующую папку:
   app/src/main/res/
   Сохраните структуру папок mipmap-* и mipmap-anydpi-v26.
   Файл values/ic_launcher_colors.xml можно добавить в существующую папку values.
   Если в values уже есть colors.xml, не заменяйте его: добавьте в него строку
   <color name="ic_launcher_background">#06130D</color>
   внутрь существующего <resources>.

3. Проверьте app/src/main/AndroidManifest.xml.
   Внутри тега <application> должны быть атрибуты:
   android:icon="@mipmap/ic_launcher"
   android:roundIcon="@mipmap/ic_launcher_round"

4. Запустите GitHub Actions → Build APK и установите новый APK.

Состав:
- mipmap-mdpi / hdpi / xhdpi / xxhdpi / xxxhdpi — обычные иконки и adaptive foreground;
- mipmap-anydpi-v26 — adaptive icon XML для Android 8.0+;
- values/ic_launcher_colors.xml — тёмный фон adaptive icon;
- ic_launcher_512.png — изображение 512×512 для магазина/резерва.

Важно: не удаляйте остальные файлы проекта. Если в папках уже есть ресурсы,
добавляйте/заменяйте только файлы с именами ic_launcher*.
