# HTML Wallpaper (Android)

App cài file HTML làm hình nền động, chạy được trang dùng WebGL (ví dụ Spine live wallpaper
xuất ra 1 file HTML). Ý tưởng và kiến trúc tương tự Loomview
(WallpaperService + WebView đặt trong Presentation trên VirtualDisplay).

## Tính năng
- Thư viện nhiều file HTML: thêm nhiều file một lúc, đánh dấu yêu thích (★), sắp xếp theo yêu thích rồi
  đến dùng gần đây, xoá khỏi thư viện.
- Chất lượng hình: Gốc 100% / Chuẩn 75% / Tiết kiệm 50%.
- Giới hạn FPS: 30 / 60 / không giới hạn. Pin <= 20% và không sạc thì tự hạ xuống 30 FPS (tắt được).
- Âm thanh: bật/tắt và chỉnh âm lượng 0-300% (nhân với âm lượng gốc của trang).
- Cảm ứng: cú chạm được chuyển vào trang (cả lệnh "tap" mà nhiều launcher gửi cho hình nền).
- Gyro: gửi sự kiện `deviceorientation` chuẩn cho trang.
- Khoá máy / mở app khác thì tự dừng render, dừng nhạc, tắt cảm biến.
- Khi bật lại màn hình (sau khi tắt): chạy lại cảnh đang hiện (A hoặc B), hoặc luôn về cảnh A, hoặc giữ nguyên;
  có tuỳ chọn phát lại nhạc từ đầu. Với file dạng A/B như char067902 (có hàm `show`; biến cảnh là `scene` hoặc `n`) app gọi thẳng
  `show(n)` / `show(0)`. Trang nào cũng nhận sự kiện `wallpaperwake`
  (`window.addEventListener('wallpaperwake', e => { ...; e.preventDefault(); })`), gọi `preventDefault()`
  nếu muốn tự xử lý.
- Bản debug dùng khoá ký cố định (`app/debug.keystore`) nên các lần build sau cài đè lên được, không mất thư viện.
  Lần đầu chuyển sang khoá này vẫn phải gỡ bản cũ một lần.
- Giao diện sáng/tối theo hệ thống.

## Có APK mà không cần Android Studio (GitHub Actions)
Android Studio chỉ chạy trên máy tính. Điện thoại chỉ cần file APK. Nếu không muốn cài Android Studio,
để GitHub build giúp:
1. Tạo tài khoản GitHub, tạo repository mới (ví dụ `HtmlWallpaper`).
2. Đẩy TOÀN BỘ thư mục này lên repository, nhớ có cả thư mục `.github`
   (trên máy tính: Add file > Upload files, rồi kéo thả cả thư mục vào; hoặc dùng git push).
3. Vào tab Actions > "Build APK" > Run workflow (hoặc tự chạy sau mỗi lần push). Đợi khoảng 5-10 phút.
4. Mở lần chạy đã xong, kéo xuống mục Artifacts, tải `HtmlWallpaper-apk` (file zip chứa `app-debug.apk`).
5. Giải nén, chép APK sang điện thoại, mở lên cài (cho phép "cài từ nguồn không rõ" nếu máy hỏi).

## Hoặc build bằng Android Studio (trên máy tính)
1. Open thư mục `HtmlWallpaper`, đợi Gradle sync.
2. Build > Build APK(s). File ra: `app/build/outputs/apk/debug/app-debug.apk`.

## Dùng
1. Mở app, bấm "Thêm file HTML", chọn một hoặc nhiều file .html.
2. Chạm vào một file trong thư viện để chọn, rồi bấm "Đặt làm hình nền" và xác nhận ở màn hình xem trước.
3. Muốn đổi sang file khác: mở app, chạm file khác, hình nền đổi ngay (không cần đặt lại).

## Yêu cầu
Android 8.0 trở lên (minSdk 26), điện thoại có Android System WebView / Chrome bản mới.
