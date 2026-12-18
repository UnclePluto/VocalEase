import os
from datetime import timedelta
from pathlib import Path

from django.core.exceptions import ImproperlyConfigured


def _integer_env_or_raw(name, default):
    raw = os.getenv(name, str(default))
    try:
        return int(raw)
    except (TypeError, ValueError):
        # 配置检查负责给出稳定诊断；settings import 本身不得因拼写错误 traceback。
        return raw

BASE_DIR = Path(__file__).resolve().parents[2]

SECRET_KEY = os.getenv("DJANGO_SECRET_KEY", "")
settings_module = os.getenv("DJANGO_SETTINGS_MODULE", "")
DEBUG = os.getenv("DJANGO_DEBUG", "false").lower() == "true"
if (
    (not SECRET_KEY or SECRET_KEY == "change-me" or len(SECRET_KEY.encode()) < 32)
    and settings_module not in {
    "vocaease.settings.local",
    "vocaease.settings.test",
    "vocaease.settings.postgresql_test",
    }
):
    raise ImproperlyConfigured("生产环境必须配置至少 32 字节且非示例值的 DJANGO_SECRET_KEY")
ALLOWED_HOSTS = [host for host in os.getenv("DJANGO_ALLOWED_HOSTS", "localhost,127.0.0.1").split(",") if host]
SECURE_SSL_REDIRECT = os.getenv("DJANGO_SECURE_SSL_REDIRECT", "false").lower() == "true"
SECURE_HSTS_SECONDS = _integer_env_or_raw("DJANGO_SECURE_HSTS_SECONDS", 0)
SECURE_HSTS_INCLUDE_SUBDOMAINS = os.getenv("DJANGO_SECURE_HSTS_INCLUDE_SUBDOMAINS", "false").lower() == "true"
SECURE_HSTS_PRELOAD = os.getenv("DJANGO_SECURE_HSTS_PRELOAD", "false").lower() == "true"
SECURE_PROXY_SSL_HEADER = ("HTTP_X_FORWARDED_PROTO", "https")
SESSION_COOKIE_SECURE = not DEBUG
CSRF_COOKIE_SECURE = not DEBUG

INSTALLED_APPS = [
    "django.contrib.admin",
    "django.contrib.auth",
    "django.contrib.contenttypes",
    "django.contrib.sessions",
    "django.contrib.messages",
    "django.contrib.staticfiles",
    "rest_framework",
    "drf_spectacular",
    "apps.accounts",
    "apps.audit",
    "apps.doctors",
    "apps.patients",
    "apps.media",
    "apps.songs",
    "apps.analysis",
    "apps.singing",
    "apps.analytics",
    "apps.app_releases",
]

MIDDLEWARE = [
    "common.middleware.RequestIdMiddleware",
    "django.middleware.security.SecurityMiddleware",
    "django.contrib.sessions.middleware.SessionMiddleware",
    "django.middleware.common.CommonMiddleware",
    "django.middleware.csrf.CsrfViewMiddleware",
    "django.contrib.auth.middleware.AuthenticationMiddleware",
    "django.contrib.messages.middleware.MessageMiddleware",
    "django.middleware.clickjacking.XFrameOptionsMiddleware",
]

ROOT_URLCONF = "vocaease.urls"
TEMPLATES = [
    {
        "BACKEND": "django.template.backends.django.DjangoTemplates",
        "DIRS": [],
        "APP_DIRS": True,
        "OPTIONS": {
            "context_processors": [
                "django.template.context_processors.request",
                "django.contrib.auth.context_processors.auth",
                "django.contrib.messages.context_processors.messages",
            ],
        },
    },
]

DATABASES = {
    "default": {
        "ENGINE": "django.db.backends.postgresql",
        "NAME": os.getenv("POSTGRES_DB", "vocaease"),
        "USER": os.getenv("POSTGRES_USER", "vocaease"),
        "PASSWORD": os.getenv("POSTGRES_PASSWORD", "vocaease"),
        "HOST": os.getenv("POSTGRES_HOST", "localhost"),
        "PORT": os.getenv("POSTGRES_PORT", "5432"),
    }
}

CACHES = {
    "default": {
        "BACKEND": "django.core.cache.backends.redis.RedisCache",
        "LOCATION": os.getenv("REDIS_URL", "redis://localhost:6379/0"),
    }
}

AUTH_USER_MODEL = "accounts.User"

AUTH_REFRESH_COOKIE_NAME = "refresh_token"
AUTH_REFRESH_CSRF_COOKIE_NAME = "refresh_csrf_token"
AUTH_REFRESH_COOKIE_SECURE = not DEBUG
AUTH_WEB_ALLOWED_ORIGINS = [
    origin.strip().rstrip("/")
    for origin in os.getenv("AUTH_WEB_ALLOWED_ORIGINS", "").split(",")
    if origin.strip()
]

SIMPLE_JWT = {
    "ACCESS_TOKEN_LIFETIME": timedelta(minutes=15),
    "REFRESH_TOKEN_LIFETIME": timedelta(days=1),
}

REST_FRAMEWORK = {
    "EXCEPTION_HANDLER": "common.api.errors.exception_handler",
    "DEFAULT_AUTHENTICATION_CLASSES": [
        "apps.accounts.tokens.ActiveUserJWTAuthentication",
    ],
    "DEFAULT_SCHEMA_CLASS": "common.api.schema.VocaEaseAutoSchema",
    "DEFAULT_PERMISSION_CLASSES": [
        "rest_framework.permissions.IsAuthenticated",
        "common.api.permissions.MustChangePasswordPermission",
    ],
    "DEFAULT_THROTTLE_CLASSES": [
        "rest_framework.throttling.AnonRateThrottle",
        "rest_framework.throttling.UserRateThrottle",
    ],
    "DEFAULT_THROTTLE_RATES": {
        "anon": "60/min",
        "user": "120/min",
        "auth_login": "10/min",
        "auth_refresh": "30/min",
        "auth_change_password": "10/min",
        "auth_logout": "30/min",
        "auth_reset_password": "5/min",
        "credential_upload": "10/min",
    },
}

SPECTACULAR_SETTINGS = {
    "TITLE": "VocaEase API",
    "DESCRIPTION": "VocaEase 医生后台与患者端共享服务 API",
    "VERSION": "1.0.0",
    "SERVE_INCLUDE_SCHEMA": False,
    "COMPONENT_SPLIT_REQUEST": True,
}

CELERY_BROKER_URL = os.getenv("CELERY_BROKER_URL", os.getenv("REDIS_URL", "redis://localhost:6379/0"))
CELERY_RESULT_BACKEND = os.getenv("CELERY_RESULT_BACKEND", os.getenv("REDIS_URL", "redis://localhost:6379/0"))
CELERY_ACCEPT_CONTENT = ["json"]
CELERY_TASK_SERIALIZER = "json"
CELERY_RESULT_SERIALIZER = "json"
CELERY_TASK_ALWAYS_EAGER = os.getenv("CELERY_TASK_ALWAYS_EAGER", "false").lower() == "true"
CELERY_TASK_EAGER_PROPAGATES = os.getenv("CELERY_TASK_EAGER_PROPAGATES", "false").lower() == "true"
_analysis_lease_raw = os.getenv("ANALYSIS_TASK_LEASE_SECONDS", "300")
try:
    ANALYSIS_TASK_LEASE_SECONDS = int(_analysis_lease_raw)
except (TypeError, ValueError):
    # 配置错误由 Django system check 稳定报告，避免 settings 导入阶段 traceback。
    ANALYSIS_TASK_LEASE_SECONDS = 0
CELERY_BEAT_SCHEDULE = {
    "recover-reference-pitch": {"task": "apps.songs.tasks.recover_reference_pitch_tasks", "schedule": 30.0},
    "recover-analysis-tasks": {
        "task": "apps.analysis.tasks.recover_analysis_tasks_task",
        "schedule": 60.0,
        "kwargs": {"batch_size": 100},
    },
    "refresh-song-availability": {
        "task": "apps.songs.tasks.start_song_availability_scan_task",
        "schedule": 60.0,
        "kwargs": {"batch_size": 100},
    },
    "recover-export-jobs": {
        "task": "apps.analytics.tasks.recover_export_jobs_task",
        "schedule": 60.0,
        "kwargs": {"batch_size": 100},
    },
}

LANGUAGE_CODE = "zh-hans"
TIME_ZONE = "Asia/Shanghai"
USE_I18N = True
USE_TZ = True
STATIC_URL = "static/"
DEFAULT_AUTO_FIELD = "django.db.models.BigAutoField"

MEDIA_BACKEND = os.getenv("MEDIA_BACKEND", "qiniu")
MEDIA_ENVIRONMENT = os.getenv("MEDIA_ENVIRONMENT", "production")
MEDIA_LOCAL_ROOT = os.getenv("MEDIA_LOCAL_ROOT", str(BASE_DIR / "private-media"))
MEDIA_UPLOAD_GRANT_TTL_SECONDS = int(os.getenv("MEDIA_UPLOAD_GRANT_TTL_SECONDS", "900"))
MEDIA_PRIVATE_URL_TTL_SECONDS = _integer_env_or_raw("MEDIA_PRIVATE_URL_TTL_SECONDS", 600)
MEDIA_AUDIO_MAX_BYTES = int(os.getenv("MEDIA_AUDIO_MAX_BYTES", str(50 * 1024 * 1024)))
MEDIA_VIDEO_MAX_BYTES = int(os.getenv("MEDIA_VIDEO_MAX_BYTES", str(500 * 1024 * 1024)))
MEDIA_OTHER_MAX_BYTES = int(os.getenv("MEDIA_OTHER_MAX_BYTES", str(10 * 1024 * 1024)))
MEDIA_SCANNER_MAX_MARKERS = min(int(os.getenv("MEDIA_SCANNER_MAX_MARKERS", "1000")), 1000)
MEDIA_SCANNER_MAX_MARKER_BYTES = min(int(os.getenv("MEDIA_SCANNER_MAX_MARKER_BYTES", str(64 * 1024))), 64 * 1024)
QINIU_ACCESS_KEY = os.getenv("QINIU_ACCESS_KEY", "")
QINIU_SECRET_KEY = os.getenv("QINIU_SECRET_KEY", "")
QINIU_BUCKET = os.getenv("QINIU_BUCKET", "")
QINIU_DOMAIN = os.getenv("QINIU_DOMAIN", "")
QINIU_CALLBACK_URL = os.getenv("QINIU_CALLBACK_URL", "")
QINIU_UPLOAD_URL = os.getenv("QINIU_UPLOAD_URL", "https://up.qiniup.com")
QINIU_RS_HOST = os.getenv("QINIU_RS_HOST", "https://rs.qiniu.com")
QINIU_STAT_TIMEOUT_SECONDS = float(os.getenv("QINIU_STAT_TIMEOUT_SECONDS", "5"))

ANALYTICS_SYNC_EXPORT_LIMIT = _integer_env_or_raw("ANALYTICS_SYNC_EXPORT_LIMIT", 1000)
ANALYTICS_EXPORT_TTL_SECONDS = _integer_env_or_raw("ANALYTICS_EXPORT_TTL_SECONDS", 86400)
ANALYTICS_EXPORT_LEASE_SECONDS = _integer_env_or_raw("ANALYTICS_EXPORT_LEASE_SECONDS", 300)
ANALYTICS_EXPORT_HEARTBEAT_SECONDS = _integer_env_or_raw("ANALYTICS_EXPORT_HEARTBEAT_SECONDS", 60)
ANALYTICS_EXPORT_MAX_ATTEMPTS = _integer_env_or_raw("ANALYTICS_EXPORT_MAX_ATTEMPTS", 4)
ANALYTICS_AUTO_DISPATCH_EXPORTS = not CELERY_TASK_ALWAYS_EAGER

if settings_module not in {"vocaease.settings.local", "vocaease.settings.test", "vocaease.settings.postgresql_test"}:
    if MEDIA_ENVIRONMENT in {"", "local", "test"}:
        raise ImproperlyConfigured(
            "生产环境必须把 MEDIA_ENVIRONMENT 设置为独立的非 local/test 命名空间"
        )
    if MEDIA_BACKEND != "qiniu" or not all((QINIU_ACCESS_KEY, QINIU_SECRET_KEY, QINIU_BUCKET, QINIU_DOMAIN, QINIU_CALLBACK_URL)):
        raise ImproperlyConfigured("生产环境必须配置七牛私有空间凭据、域名和回调地址")

LOGGING = {
    "version": 1,
    "disable_existing_loggers": False,
    "filters": {"request_id": {"()": "common.middleware.RequestIdLogFilter"}},
    "formatters": {
        "json": {
            "format": '{"time":"%(asctime)s","level":"%(levelname)s","logger":"%(name)s","message":"%(message)s","request_id":"%(request_id)s"}',
        }
    },
    "handlers": {
        "console": {"class": "logging.StreamHandler", "filters": ["request_id"], "formatter": "json"}
    },
    "root": {"handlers": ["console"], "level": os.getenv("LOG_LEVEL", "INFO")},
}
