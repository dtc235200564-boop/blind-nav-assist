// Cấu hình cấp gốc của project Android trong monorepo (android_app/).
// Khai báo plugin dùng chung; module :app sẽ áp dụng cụ thể.
plugins {
    alias(libs.plugins.android.application) apply false
}
