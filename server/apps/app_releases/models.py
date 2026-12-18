from django.db import models

from common.models import UUIDSoftDeleteModel


APPLICATION_IDS = ("com.vocaease.patient", "com.vocaease.patient.sample")
CHANNELS = ("stable", "preview")


class AppRelease(UUIDSoftDeleteModel):
    class Status(models.TextChoices):
        DRAFT = "draft", "待发布"
        PUBLISHED = "published", "已发布"
        WITHDRAWN = "withdrawn", "已撤回"

    application_id = models.CharField(max_length=80, choices=[(value, value) for value in APPLICATION_IDS])
    channel = models.CharField(max_length=16, choices=[(value, value) for value in CHANNELS])
    version_code = models.PositiveIntegerField()
    version_name = models.CharField(max_length=64)
    notes = models.TextField(max_length=4000)
    min_sdk = models.PositiveSmallIntegerField(default=29)
    asset = models.ForeignKey("media.MediaAsset", on_delete=models.PROTECT, null=True, blank=True)
    sha256 = models.CharField(max_length=64, blank=True)
    published_at = models.DateTimeField(null=True, blank=True)
    created_at = models.DateTimeField(auto_now_add=True)
    updated_at = models.DateTimeField(auto_now=True)
    status = models.CharField(max_length=16, choices=Status.choices, default=Status.DRAFT)

    class Meta:
        ordering = ["-version_code", "-created_at"]
        constraints = [
            models.UniqueConstraint(fields=["application_id", "channel", "version_code"], name="app_release_version_unique"),
            models.CheckConstraint(condition=models.Q(version_code__gt=0), name="app_release_positive_version"),
            models.CheckConstraint(condition=models.Q(application_id__in=APPLICATION_IDS), name="app_release_application_valid"),
            models.CheckConstraint(condition=models.Q(channel__in=CHANNELS), name="app_release_channel_valid"),
            models.CheckConstraint(condition=models.Q(status__in=["draft", "published", "withdrawn"]), name="app_release_status_valid"),
        ]
