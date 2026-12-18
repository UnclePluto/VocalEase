import hashlib
import io
import zipfile

from django.conf import settings
from django.db import transaction
from django.utils import timezone
from rest_framework.exceptions import APIException, ValidationError

from apps.audit.services import record
from apps.media.backends.local import LocalStorageBackend
from apps.media.contracts import StorageValidationError, max_size_for
from apps.media.readers import read_verified_asset_bytes
from apps.media.services import backend_for_asset, create_upload_grant, ensure_local_asset_layout

from .models import AppRelease


APK_MIME = "application/vnd.android.package-archive"


class ReleaseConflict(APIException):
    status_code = 409
    default_code = "app_release_conflict"
    default_detail = "版本状态已变化，请刷新后重试"


def issue_package_upload(*, release_id, size, actor, request_id):
    with transaction.atomic():
        release = AppRelease.objects.select_for_update().get(pk=release_id)
        if release.status != AppRelease.Status.DRAFT:
            raise ReleaseConflict("仅待发布版本可以上传安装包")
        asset, grant = create_upload_grant(owner_type="system", owner_id=release.id,
                                          media_type="app_package", mime=APK_MIME, size=size)
        release.asset = asset
        release.save(update_fields=["asset", "updated_at"])
        record(actor=actor, action="app_release.upload", target=release,
               changes={"asset_id": str(asset.id)}, request_id=request_id)
    return asset, grant


def publish_release(*, release_id, actor, request_id):
    release = AppRelease.objects.select_related("asset").get(pk=release_id)
    if release.status == AppRelease.Status.PUBLISHED:
        return release
    asset = release.asset
    if not asset or asset.status != "ready" or asset.deleted_at or asset.owner_id != release.id or asset.media_type != "app_package":
        raise ReleaseConflict("请先完成安装包上传")
    try:
        content = read_verified_asset_bytes(asset=asset, max_bytes=max_size_for("app_package"), label="安装包")
        with zipfile.ZipFile(io.BytesIO(content)) as archive:
            if "AndroidManifest.xml" not in archive.namelist():
                raise ValidationError({"asset": "文件缺少 AndroidManifest.xml，请上传 APK 安装包"})
    except (StorageValidationError, zipfile.BadZipFile) as error:
        raise ValidationError({"asset": "安装包校验失败，请重新上传"}) from error
    digest = hashlib.sha256(content).hexdigest()
    with transaction.atomic():
        locked = AppRelease.objects.select_for_update().get(pk=release.id)
        if locked.asset_id != asset.id or locked.status != release.status:
            raise ReleaseConflict()
        locked.sha256 = digest
        locked.status = AppRelease.Status.PUBLISHED
        locked.published_at = timezone.now()
        locked.save(update_fields=["sha256", "status", "published_at", "updated_at"])
        record(actor=actor, action="app_release.publish", target=locked,
               changes={"version_code": locked.version_code, "sha256": digest}, request_id=request_id)
    return locked


def withdraw_release(*, release_id, actor, request_id):
    with transaction.atomic():
        release = AppRelease.objects.select_for_update().get(pk=release_id)
        if release.status == AppRelease.Status.DRAFT:
            raise ReleaseConflict("待发布版本尚未发布")
        release.status = AppRelease.Status.WITHDRAWN
        release.save(update_fields=["status", "updated_at"])
        record(actor=actor, action="app_release.withdraw", target=release, changes={}, request_id=request_id)
    return release


def release_download(release, request):
    asset = release.asset
    if asset.backend == "local":
        asset = ensure_local_asset_layout(asset=asset)
    backend = backend_for_asset(asset)
    ttl = max(600, settings.MEDIA_PRIVATE_URL_TTL_SECONDS)
    if isinstance(backend, LocalStorageBackend):
        private = backend.create_private_url(asset.object_key, ttl_seconds=ttl,
                                             asset_id=asset.id, expected_generation=asset.manifest_generation)
    else:
        private = backend.create_private_url(asset.object_key, ttl_seconds=ttl)
    return {"id": str(release.id), "application_id": release.application_id, "channel": release.channel,
            "version_code": release.version_code, "version_name": release.version_name, "notes": release.notes,
            "min_sdk": release.min_sdk, "size": asset.size, "sha256": release.sha256,
            "download_url": request.build_absolute_uri(private.url), "expires_at": private.expires_at.isoformat()}
