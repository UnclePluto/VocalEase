import hashlib
import io
import zipfile
from urllib.parse import urlsplit

import pytest
from rest_framework.test import APIClient

from apps.accounts.models import Role, User
from apps.app_releases.models import AppRelease


pytestmark = pytest.mark.django_db


@pytest.fixture
def administrator(tmp_path, settings):
    settings.REST_FRAMEWORK = {**settings.REST_FRAMEWORK, "EXCEPTION_HANDLER": "rest_framework.views.exception_handler"}
    settings.MEDIA_BACKEND = "local"
    (tmp_path / "media").mkdir()
    settings.MEDIA_LOCAL_ROOT = str(tmp_path / "media")
    user = User.objects.create_user(login_id="release-admin", password="888888", role=Role.SYSTEM_ADMIN,
                                    must_change_password=False)
    client = APIClient()
    client.force_authenticate(user)
    return client


def package_bytes(valid=True):
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w") as archive:
        archive.writestr("AndroidManifest.xml" if valid else "unrelated.txt", "APK manifest fixture")
        archive.writestr("classes.dex", b"dex fixture")
    return output.getvalue()


def create_release(client, code=7, sdk=29):
    result = client.post("/api/v1/admin/app-releases/", {
        "application_id": "com.vocaease.patient.sample", "channel": "preview", "version_code": code,
        "version_name": f"1.1.{code - 6}", "notes": "演唱与在线更新优化", "min_sdk": sdk,
    }, format="json")
    assert result.status_code == 201, result.data
    return result.data["data"]["id"]


def upload(client, release_id, content):
    grant = client.post(f"/api/v1/admin/app-releases/{release_id}/upload-grant/", {"size": len(content)}, format="json")
    assert grant.status_code == 201, grant.data
    data = grant.data["data"]
    response = client.put(data["upload_url"], content, content_type="application/vnd.android.package-archive")
    assert response.status_code == 204, getattr(response, "data", None)
    response = client.post(f"/api/v1/admin/media/{data['asset_id']}/complete/", {}, format="json")
    assert response.status_code == 200, response.data


def latest(version=6, sdk=35, application="com.vocaease.patient.sample", channel="preview"):
    return APIClient().get("/api/v1/app-updates/latest/", {
        "application_id": application, "channel": channel, "version_code": version, "sdk": sdk,
    })


def test_publish_download_and_withdraw_round_trip(administrator):
    release_id = create_release(administrator)
    content = package_bytes()
    upload(administrator, release_id, content)
    assert latest().data["data"]["release"] is None
    published = administrator.post(f"/api/v1/admin/app-releases/{release_id}/publish/")
    assert published.status_code == 200, published.data
    result = latest().data["data"]["release"]
    assert result["sha256"] == hashlib.sha256(content).hexdigest()
    assert result["size"] == len(content) and result["version_code"] == 7
    url = urlsplit(result["download_url"])
    download = APIClient().get(url.path + "?" + url.query)
    assert download.status_code == 200
    assert b"".join(download.streaming_content) == content
    assert latest(version=7).data["data"]["release"] is None
    assert administrator.post(f"/api/v1/admin/app-releases/{release_id}/withdraw/").status_code == 200
    assert latest().data["data"]["release"] is None


def test_query_matches_application_channel_and_sdk(administrator):
    for code, sdk in [(7, 29), (8, 36)]:
        release_id = create_release(administrator, code=code, sdk=sdk)
        upload(administrator, release_id, package_bytes())
        assert administrator.post(f"/api/v1/admin/app-releases/{release_id}/publish/").status_code == 200
    assert latest(sdk=35).data["data"]["release"]["version_code"] == 7
    assert latest(sdk=36).data["data"]["release"]["version_code"] == 8
    assert latest(application="com.vocaease.patient").data["data"]["release"] is None
    assert latest(channel="stable").data["data"]["release"] is None


def test_doctors_and_anonymous_users_cannot_publish(administrator):
    release_id = create_release(administrator)
    doctor = User.objects.create_user(login_id="release-doctor", password="888888", role=Role.DOCTOR,
                                     must_change_password=False)
    client = APIClient()
    client.force_authenticate(doctor)
    assert client.get("/api/v1/admin/app-releases/").status_code == 403
    assert client.post(f"/api/v1/admin/app-releases/{release_id}/publish/").status_code == 403
    assert client.post("/api/v1/admin/media/upload-grants/", {
        "owner_type": "system", "owner_id": release_id, "media_type": "app_package",
        "mime": "application/vnd.android.package-archive", "size": 100,
    }, format="json").status_code == 403
    assert APIClient().get("/api/v1/admin/app-releases/").status_code in (401, 403)


def test_incomplete_or_invalid_packages_remain_drafts(administrator):
    release_id = create_release(administrator)
    assert administrator.post(f"/api/v1/admin/app-releases/{release_id}/publish/").status_code == 409
    upload(administrator, release_id, package_bytes(valid=False))
    assert administrator.post(f"/api/v1/admin/app-releases/{release_id}/publish/").status_code == 400
    assert AppRelease.objects.get(pk=release_id).status == "draft"


def test_published_assets_are_immutable_and_duplicate_versions_conflict(administrator):
    release_id = create_release(administrator)
    upload(administrator, release_id, package_bytes())
    url = f"/api/v1/admin/app-releases/{release_id}/publish/"
    assert administrator.post(url).status_code == 200
    assert administrator.post(url).status_code == 200
    assert administrator.post(f"/api/v1/admin/app-releases/{release_id}/upload-grant/", {"size": 100}, format="json").status_code == 409
    existing = AppRelease.objects.get(pk=release_id)
    duplicate = administrator.post("/api/v1/admin/app-releases/", {
        "application_id": existing.application_id, "channel": existing.channel, "version_code": existing.version_code,
        "version_name": existing.version_name, "notes": existing.notes, "min_sdk": existing.min_sdk,
    }, format="json")
    assert duplicate.status_code == 409
