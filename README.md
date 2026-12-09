# Sổ chi tiêu (Android)

App Android theo dõi thu chi cá nhân. App tự đọc Gmail ngay trên điện thoại (chỉ đọc) và tạo giao dịch từ:

- Vietcombank: biên lai chuyển tiền và thanh toán
- HSBC: thông báo giao dịch thẻ tín dụng (kèm dư nợ, nên suy ra được tiền trả thẻ hoặc hoàn tiền)
- Shopee: thanh toán thành công, giao hàng thành công, huỷ đơn
- TikTok Shop: xác nhận đơn, huỷ đơn

Có biểu đồ theo ngày, theo danh mục, theo tài khoản, so sánh 6 tháng; thêm hoặc sửa giao dịch (giao dịch đã sửa không bị ghi đè khi đồng bộ lại); đối soát số dư để suy ra tiền vào; xuất CSV; sao lưu và khôi phục JSON.

Dữ liệu chỉ nằm trên điện thoại. Không có máy chủ nào khác ngoài Google.

## Cách hoạt động

- Giao diện là trang web trong `app/src/main/assets/index.html`, chạy trong WebView.
- `MainActivity.kt` lo phần Android: xin quyền Gmail bằng Google Identity (`gmail.readonly`), gọi Gmail API, lưu và mở file.
- Mỗi lần đẩy code lên nhánh `main`, GitHub Actions build APK đã ký và tạo Release `v1.0.<số lần chạy>`. Obtainium theo dõi các Release đó để cài và cập nhật.

## Cài đặt lần đầu

### 1. Khoá ký (GitHub Secrets)

Vào **Settings › Secrets and variables › Actions › New repository secret** của repo và tạo 4 secret:

| Tên | Giá trị |
|---|---|
| `KEYSTORE_BASE64` | nội dung file keystore, mã hoá base64 trên một dòng |
| `KEYSTORE_PASSWORD` | mật khẩu keystore |
| `KEY_ALIAS` | `sochitieu` |
| `KEY_PASSWORD` | mật khẩu khoá (giống mật khẩu keystore) |

Tự tạo keystore mới (nếu cần):

```bash
keytool -genkeypair -keystore release.jks -storetype PKCS12 -alias sochitieu \
  -keyalg RSA -keysize 2048 -validity 36500
base64 -w0 release.jks   # dán kết quả vào KEYSTORE_BASE64
keytool -list -v -keystore release.jks | grep SHA1   # SHA-1 cho Google Cloud
```

Giữ bản sao keystore cẩn thận: mất nó thì không cập nhật được app đã cài (phải gỡ và cài lại), và phải khai báo SHA-1 mới trên Google Cloud.

Sau khi thêm secret, vào tab **Actions › Build & Release APK › Run workflow** để build lại. Trang kết quả của lần chạy có in SHA-1.

### 2. Google Cloud (cho app quyền đọc Gmail)

1. Mở https://console.cloud.google.com/ , tạo project mới (ví dụ `so-chi-tieu`).
2. **APIs & Services › Library**, tìm **Gmail API**, bấm **Enable**.
3. **Google Auth Platform** (hoặc **OAuth consent screen**): bấm Get started, App name `Sổ chi tiêu`, email hỗ trợ là Gmail của bạn, Audience chọn **External**, điền email liên hệ, đồng ý và Create.
4. Trong **Audience**: giữ trạng thái **Testing**, mục **Test users** bấm **Add users** và thêm chính Gmail của bạn.
5. Trong **Data access** (Scopes): **Add or remove scopes**, thêm `https://www.googleapis.com/auth/gmail.readonly`, Save.
6. Trong **Clients** (Credentials): **Create client**, Application type **Android**:
   - Package name: `io.github.mrhieu2598.sochitieu`
   - SHA-1: SHA-1 của keystore ở bước 1
   - Create. Không cần tải file gì về, không cần dán Client ID vào app.

Lần đầu bấm **Đồng bộ ngay**, Google sẽ cảnh báo "Google hasn't verified this app": bấm **Continue** (đây là app của chính bạn), rồi cho phép đọc Gmail.

### 3. Cài bằng Obtainium

1. Cài Obtainium trên điện thoại.
2. **Add App**, App source URL: `https://github.com/Mrhieu2598/so-chi-tieu`, bấm **Add**.
3. Bấm **Install**. Từ đó mỗi khi có Release mới, Obtainium báo cập nhật.

## Phát triển

- Sửa giao diện hoặc logic đọc email: `app/src/main/assets/index.html`.
- Build thử trên máy: `./gradlew assembleDebug` (cần Android SDK).
