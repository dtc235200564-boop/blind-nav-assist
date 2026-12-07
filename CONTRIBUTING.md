# Quy tắc làm việc với Git

## Nhánh
| Nhánh | Dùng cho | Ai được merge |
|---|---|---|
| `main` | Code ổn định, luôn build được | Chỉ merge qua Pull Request (PR) |
| `dev` | Nơi gộp việc hằng ngày | Merge qua PR, cần 1 người duyệt |
| `feature/tv<số>-<mô-tả>` | Việc của từng người | Chủ nhánh |
| `fix/tv<số>-<mô-tả>` | Sửa lỗi | Chủ nhánh |

Ví dụ: `feature/tv1-export-yolo`, `feature/tv2-calib-affine`, `feature/tv3-camerax`, `feature/tv4-ringbuffer`.

## Quy trình mỗi việc
1. `git checkout dev && git pull`
2. `git checkout -b feature/tv4-ten-viec`
3. Code, commit nhỏ, thường xuyên.
4. `git push -u origin feature/tv4-ten-viec`
5. Mở PR vào `dev`, nhờ 1 người duyệt, rồi merge.
6. Cuối tuần (sau họp Gate) TV4 merge `dev` sang `main`.

## Commit message
`<loại>(<phạm vi>): <mô tả ngắn>`. Loại: `feat`, `fix`, `test`, `docs`, `data`, `chore`.

Ví dụ: `feat(core): add DynamicRingBuffer`, `docs(contracts): add HazardAlert schema`.

## Thay đổi `contracts/`
- `contracts/` là **thỏa thuận chung**: mọi thay đổi phải qua PR và được **cả 4 thành viên** đồng ý.
- Thêm trường không bắt buộc: tăng `schema_version` phụ (1.0 → 1.1). Đổi tên hoặc xóa trường: tăng chính (1.x → 2.0) và báo cả nhóm.
- Sửa schema thì sửa luôn file trong `contracts/examples/` và chạy `python scripts/validate_contracts.py`.

## KHÔNG commit
- Video, ảnh thô chưa Auto-Blur (vi phạm quyền riêng tư).
- File model lớn (`.tflite`, `.onnx`, `.pt`): chia sẻ qua Google Drive, ghi link vào README của thư mục.
- Mật khẩu, API key, file `local.properties`.
