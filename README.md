# DonutBaseSpawner

Plugin Paper 1.21.x (Java 21) spawn base từ schematic ngầm dưới Y=30, trong vùng 30k x 30k, kèm `/kit` raid.
Cần **WorldEdit** hoặc **FastAsyncWorldEdit** trên server.

## Build

**Cách 1 - GitHub Actions (không cần cài gì):**
1. Tạo repo GitHub, đẩy toàn bộ thư mục này lên (kể cả `.github`).
2. Tab **Actions** -> workflow `build` tự chạy (hoặc bấm *Run workflow*).
3. Chạy xong, mở lần chạy đó, tải artifact **DonutBaseSpawner** -> giải nén ra file `.jar`.

**Cách 2 - Trên máy:** cài JDK 21 và Maven, chạy `mvn package`. File nằm ở `target/DonutBaseSpawner-1.0.0.jar`.

## Cài đặt
1. Bỏ file `.jar` và WorldEdit/FAWE vào `plugins/`, khởi động server một lần.
2. Bỏ file `.schem` / `.schematic` vào `plugins/DonutBaseSpawner/schematics/`.
3. Chỉnh `plugins/DonutBaseSpawner/config.yml`, rồi `/donutbase reload`.

## Lệnh
| Lệnh | Quyền | Việc |
|---|---|---|
| `/donutbase spawn [tên_file] [now]` | donutbase.admin | Tạo 1 base, báo tọa độ. `now` = cho hiện ngay |
| `/donutbase reload` | donutbase.admin | Tải lại config + schematic |
| `/donutbase list` | donutbase.admin | Liệt kê schematic |
| `/donutbase bases` | donutbase.admin | Liệt kê base đã spawn và trạng thái |
| `/kit` | donutbase.kit (mặc định mọi người) | Nhận 3 hộp Shulker trang bị |

## Cách ẩn base
`/donutbase spawn` chỉ ghi vị trí vào `bases.yml`. Khối thật (vỏ, hố, schematic, khối đánh dấu) chỉ được tạo khi có người chơi
ở Y <= `reveal.trigger-y` và cách tâm base <= `reveal.trigger-radius`. Trước đó world chỉ có đá tự nhiên nên Freecam/X-Ray/ESP không có gì để thấy.
Sau khi hiện, base là khối thật vĩnh viễn trong world.
