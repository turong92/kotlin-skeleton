# 따뜻하게 유지 — Scheduler 가 주기로 헬스 주소를 GET (선언에 cloudrun.keep_warm 이 있을 때만).
mock_provider "google" {}
mock_provider "random" {}
mock_provider "cloudflare" {}

override_data {
  target = data.google_project.this
  values = { number = "123456789012" }
}

variables {
  project_id            = "acme-proj"
  region                = "asia-northeast3"
  github_repository     = "acme-org/acme-api"
  cloudflare_account_id = "0123456789abcdef0123456789abcdef"
  cloudflare_zone_id    = "fedcba9876543210fedcba9876543210"
  app                   = yamldecode(file("tests/fixtures/app-keepwarm.yaml"))
}

run "no_job_without_keep_warm" {
  command = plan
  variables {
    app = yamldecode(file("tests/fixtures/app.yaml"))
  }

  assert {
    condition     = length(google_cloud_scheduler_job.keep_warm) == 0
    error_message = "keep_warm 이 없으면 작업을 만들지 않는다"
  }
}

run "gets_health_on_the_declared_schedule" {
  command = plan

  assert {
    condition     = google_cloud_scheduler_job.keep_warm[0].name == "acme-keep-warm"
    error_message = "작업 이름은 N-keep-warm"
  }
  assert {
    condition     = google_cloud_scheduler_job.keep_warm[0].schedule == "*/10 0-2,8-23 * * *" && google_cloud_scheduler_job.keep_warm[0].time_zone == "Asia/Seoul"
    error_message = "선언의 schedule, 시간대 Asia/Seoul"
  }
  assert {
    condition     = google_cloud_scheduler_job.keep_warm[0].http_target[0].http_method == "GET" && google_cloud_scheduler_job.keep_warm[0].http_target[0].uri == "https://acme-api-123456789012.asia-northeast3.run.app/health"
    error_message = "path 를 비우면 선언의 health 를 결정적 run.app 주소로 GET"
  }
  assert {
    condition     = length(google_cloud_scheduler_job.keep_warm[0].http_target[0].oidc_token) == 0 && google_cloud_scheduler_job.keep_warm[0].http_target[0].headers == null
    error_message = "서비스가 allUsers 호출을 허용하므로 OIDC · 비밀 헤더를 붙이지 않는다"
  }
}

run "path_overrides_health" {
  command = plan
  variables {
    app = merge(yamldecode(file("tests/fixtures/app-keepwarm.yaml")), {
      cloudrun = merge(yamldecode(file("tests/fixtures/app-keepwarm.yaml")).cloudrun, { keep_warm = { schedule = "*/5 * * * *", path = "/ping" } })
    })
  }

  assert {
    condition     = google_cloud_scheduler_job.keep_warm[0].http_target[0].uri == "https://acme-api-123456789012.asia-northeast3.run.app/ping"
    error_message = "path 가 있으면 그 경로"
  }
}

run "rejects_keep_warm_without_schedule" {
  command = plan
  variables {
    app = merge(yamldecode(file("tests/fixtures/app-keepwarm.yaml")), {
      cloudrun = merge(yamldecode(file("tests/fixtures/app-keepwarm.yaml")).cloudrun, { keep_warm = {} })
    })
  }
  expect_failures = [var.app]
}
