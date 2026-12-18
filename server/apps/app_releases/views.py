from django.shortcuts import get_object_or_404
from django.db import IntegrityError, transaction
from drf_spectacular.utils import extend_schema
from rest_framework.permissions import AllowAny
from rest_framework.views import APIView

from apps.accounts.views import api_response
from apps.audit.services import record
from common.api.permissions import SystemAdminPermission
from common.api.schema import ApiEnvelopeSerializer

from .models import AppRelease
from .serializers import AppReleaseSerializer, LatestQuerySerializer, PackageUploadSerializer
from .services import ReleaseConflict, issue_package_upload, publish_release, release_download, withdraw_release


class ReleaseListView(APIView):
    permission_classes = [SystemAdminPermission]

    @extend_schema(responses=ApiEnvelopeSerializer)
    def get(self, request):
        releases = AppRelease.objects.select_related("asset").filter(deleted_at__isnull=True)
        return api_response(data={"results": AppReleaseSerializer(releases, many=True).data}, request_id=request.request_id)

    @extend_schema(request=AppReleaseSerializer, responses={201: ApiEnvelopeSerializer})
    def post(self, request):
        serializer = AppReleaseSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        try:
            with transaction.atomic():
                release = serializer.save()
        except IntegrityError as error:
            raise ReleaseConflict("此应用渠道下的内部版本号已存在，请继续上传已有草稿或使用新的版本号") from error
        record(actor=request.user, action="app_release.create", target=release,
               changes={"version_code": release.version_code}, request_id=request.request_id)
        return api_response(data=AppReleaseSerializer(release).data, request_id=request.request_id, status_code=201)


class ReleaseUploadView(APIView):
    permission_classes = [SystemAdminPermission]

    @extend_schema(request=PackageUploadSerializer, responses={201: ApiEnvelopeSerializer})
    def post(self, request, release_id):
        get_object_or_404(AppRelease, pk=release_id, deleted_at__isnull=True)
        serializer = PackageUploadSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        asset, grant = issue_package_upload(release_id=release_id, size=serializer.validated_data["size"],
                                           actor=request.user, request_id=request.request_id)
        url = grant.upload_url
        if asset.backend == "local":
            url = f"/api/v1/media/local-upload/{asset.id}/?signature={grant.upload_token}"
        data = {"asset_id": str(asset.id), "object_key": grant.object_key,
                "upload_url": url, "upload_token": "" if asset.backend == "local" else grant.upload_token,
                "fields": grant.fields or {}, "expires_at": grant.expires_at.isoformat()}
        return api_response(data=data, request_id=request.request_id, status_code=201)


class ReleasePublishView(APIView):
    permission_classes = [SystemAdminPermission]

    @extend_schema(request=None, responses=ApiEnvelopeSerializer)
    def post(self, request, release_id):
        get_object_or_404(AppRelease, pk=release_id, deleted_at__isnull=True)
        release = publish_release(release_id=release_id, actor=request.user, request_id=request.request_id)
        return api_response(data=AppReleaseSerializer(release).data, request_id=request.request_id)


class ReleaseWithdrawView(APIView):
    permission_classes = [SystemAdminPermission]

    @extend_schema(request=None, responses=ApiEnvelopeSerializer)
    def post(self, request, release_id):
        get_object_or_404(AppRelease, pk=release_id, deleted_at__isnull=True)
        release = withdraw_release(release_id=release_id, actor=request.user, request_id=request.request_id)
        return api_response(data=AppReleaseSerializer(release).data, request_id=request.request_id)


class LatestReleaseView(APIView):
    permission_classes = [AllowAny]
    authentication_classes = []

    @extend_schema(parameters=[LatestQuerySerializer], responses=ApiEnvelopeSerializer)
    def get(self, request):
        query = LatestQuerySerializer(data=request.query_params)
        query.is_valid(raise_exception=True)
        values = query.validated_data
        release = AppRelease.objects.select_related("asset").filter(
            deleted_at__isnull=True, application_id=values["application_id"], channel=values["channel"],
            version_code__gt=values["version_code"], min_sdk__lte=values["sdk"], status=AppRelease.Status.PUBLISHED,
            asset__status="ready", asset__deleted_at__isnull=True,
        ).first()
        data = {"release": release_download(release, request) if release else None}
        return api_response(data=data, request_id=request.request_id)
