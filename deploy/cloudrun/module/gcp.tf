locals {
  apis = concat([
    "run.googleapis.com",
    "artifactregistry.googleapis.com",
    "secretmanager.googleapis.com",
    "cloudscheduler.googleapis.com",
    "cloudtasks.googleapis.com",
    "iam.googleapis.com",
    "iamcredentials.googleapis.com",
    "sts.googleapis.com",
  ], local.has_monitoring ? ["monitoring.googleapis.com"] : [])
}

resource "google_project_service" "this" {
  for_each           = toset(local.apis)
  project            = var.project_id
  service            = each.key
  disable_on_destroy = false
}

# 이미지 저장소 — 태그는 불변(같은 태그를 다시 올리면 실패), 최근 2개만 남긴다(지금 것 + 롤백 하나 — 저장비)
resource "google_artifact_registry_repository" "this" {
  project       = var.project_id
  location      = var.region
  repository_id = local.name
  format        = "DOCKER"

  docker_config {
    immutable_tags = true
  }

  cleanup_policy_dry_run = false
  # 지우는 정책이 있어야 KEEP 밖의 이미지가 지워진다 (KEEP 만 있으면 아무것도 지우지 않는다)
  cleanup_policies {
    id     = "delete-old"
    action = "DELETE"
    condition {
      tag_state = "ANY"
    }
  }
  cleanup_policies {
    id     = "keep-recent-2"
    action = "KEEP"
    most_recent_versions {
      keep_count = 2
    }
  }

  depends_on = [google_project_service.this]
}

resource "google_service_account" "run" {
  project      = var.project_id
  account_id   = "${local.name}-run"
  display_name = "${local.name} Cloud Run runtime"

  depends_on = [google_project_service.this]
}

resource "google_service_account" "deploy" {
  project      = var.project_id
  account_id   = "${local.name}-deploy"
  display_name = "${local.name} deploy (WIF only)"

  depends_on = [google_project_service.this]
}

# GitHub OIDC — 이 앱 레포의 워크플로만 배포 계정을 쓴다
resource "google_iam_workload_identity_pool" "this" {
  project                   = var.project_id
  workload_identity_pool_id = "${local.name}-github"

  depends_on = [google_project_service.this]
}

resource "google_iam_workload_identity_pool_provider" "github" {
  project                            = var.project_id
  workload_identity_pool_id          = google_iam_workload_identity_pool.this.workload_identity_pool_id
  workload_identity_pool_provider_id = "github"

  attribute_mapping = {
    "google.subject"       = "assertion.sub"
    "attribute.repository" = "assertion.repository"
  }
  attribute_condition = "assertion.repository == \"${var.github_repository}\""

  oidc {
    issuer_uri = "https://token.actions.githubusercontent.com"
  }
}

resource "google_service_account_iam_member" "deploy_wif" {
  service_account_id = google_service_account.deploy.name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.this.name}/attribute.repository/${var.github_repository}"
}

# 배포 계정: 서비스 배포(allUsers 호출 허용을 걸려면 프로젝트 단위 run.admin) · 이미지 올리기 · 실행 계정으로 서비스 만들기 · 배포 확인용 비밀 읽기
resource "google_project_iam_member" "deploy_run_admin" {
  project = var.project_id
  role    = "roles/run.admin"
  member  = "serviceAccount:${google_service_account.deploy.email}"
}

resource "google_artifact_registry_repository_iam_member" "deploy_writer" {
  project    = var.project_id
  location   = var.region
  repository = google_artifact_registry_repository.this.name
  role       = "roles/artifactregistry.repoAdmin" # 실패한 후보 이미지를 지운다(워크플로) — 이 저장소 한정
  member     = "serviceAccount:${google_service_account.deploy.email}"
}

resource "google_service_account_iam_member" "deploy_acts_as_run" {
  service_account_id = google_service_account.run.name
  role               = "roles/iam.serviceAccountUser"
  member             = "serviceAccount:${google_service_account.deploy.email}"
}

resource "google_secret_manager_secret_iam_member" "deploy" {
  for_each  = local.deploy_secrets
  project   = var.project_id
  secret_id = google_secret_manager_secret.this[each.key].secret_id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${google_service_account.deploy.email}"
}

# 배포 워크플로가 SMOKE 판이 있는지 `versions list` 로 조회한다 — accessor 에는 그 권한이 없어 viewer 를 SMOKE 비밀 둘에만 준다
resource "google_secret_manager_secret_iam_member" "deploy_smoke_viewer" {
  for_each  = toset(local.smoke_secrets)
  project   = var.project_id
  secret_id = google_secret_manager_secret.this[each.key].secret_id
  role      = "roles/secretmanager.viewer"
  member    = "serviceAccount:${google_service_account.deploy.email}"
}

# 실행 계정: 서비스에 넣는 비밀마다 accessor
resource "google_secret_manager_secret_iam_member" "run" {
  for_each  = local.run_secrets
  project   = var.project_id
  secret_id = google_secret_manager_secret.this[each.key].secret_id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${google_service_account.run.email}"
}
