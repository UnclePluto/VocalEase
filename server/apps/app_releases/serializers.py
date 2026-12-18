from rest_framework import serializers

from .models import AppRelease


class AppReleaseSerializer(serializers.ModelSerializer):
    asset_status = serializers.CharField(source="asset.status", read_only=True, default=None)
    size = serializers.IntegerField(source="asset.size", read_only=True, default=None)

    class Meta:
        model = AppRelease
        validators = []
        fields = ["id", "application_id", "channel", "version_code", "version_name", "notes", "min_sdk", "status",
                  "asset", "asset_status", "size", "sha256", "published_at", "created_at"]
        read_only_fields = ["id", "status", "asset", "sha256", "published_at", "created_at"]
        extra_kwargs = {
            "version_code": {"min_value": 1, "max_value": 2_100_000_000},
            "min_sdk": {"min_value": 29, "max_value": 100},
            "notes": {"allow_blank": False},
        }


class PackageUploadSerializer(serializers.Serializer):
    size = serializers.IntegerField(min_value=1, max_value=256 * 1024 * 1024)


class LatestQuerySerializer(serializers.Serializer):
    application_id = serializers.ChoiceField(choices=AppRelease._meta.get_field("application_id").choices)
    channel = serializers.ChoiceField(choices=AppRelease._meta.get_field("channel").choices)
    version_code = serializers.IntegerField(min_value=1, max_value=2_100_000_000)
    sdk = serializers.IntegerField(min_value=29, max_value=100)
