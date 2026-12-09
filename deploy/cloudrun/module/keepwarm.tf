# 따뜻하게 유지 — 선언에 cloudrun.keep_warm 이 있을 때만. 주기로 헬스 주소를 GET 해 인스턴스가 0 으로 내려가지 않게 한다(콜드스타트 회피).
# 서비스가 allUsers 호출을 허용하고 헬스는 인증이 없으므로 OIDC · 비밀 헤더는 붙이지 않는다.
resource "google_cloud_scheduler_job" "keep_warm" {
  count            = local.has_keep_warm ? 1 : 0
  project          = var.project_id
  region           = var.region
  name             = "${local.name}-keep-warm"
  schedule         = local.keep_warm.schedule
  time_zone        = "Asia/Seoul"
  attempt_deadline = "30s"

  http_target {
    http_method = "GET"
    uri         = "${local.run_url}${try(local.keep_warm.path, var.app.health)}"
  }

  depends_on = [google_project_service.this]
}
