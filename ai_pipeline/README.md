# ai_pipeline/
Phụ trách: TV1 (Detection, dataset, export) & TV2 (Depth, calibration).

- `detection/` – train/export YOLO26n
- `depth/` – YOLO26n-depth, Depth-Anything-V2, `calibrate_affine.py`
- `classes.yaml` – danh sách 12 lớp (nguồn duy nhất cho `class_id`)
