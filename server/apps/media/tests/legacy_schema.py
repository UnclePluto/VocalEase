"""只在测试库构造发布管理功能上线之前的历史升级起点。"""
from unittest.mock import patch

from django.db import connection, migrations
from django.db.migrations.executor import MigrationExecutor
from django.db.migrations.recorder import MigrationRecorder


def prepare_before_release_management():
    executor = MigrationExecutor(connection)
    observations = executor.loader.disk_migrations[("analysis", "0007_recording_observations")]
    release = executor.loader.disk_migrations[("app_releases", "0001_initial")]
    media = executor.loader.disk_migrations[("media", "0011_remove_mediaasset_media_asset_media_type_valid_and_more")]
    with (
        patch.object(observations.operations[-1], "reverse_code", migrations.RunPython.noop),
        patch.object(release.operations[-1], "reverse_code", migrations.RunPython.noop),
        patch.object(media.operations[-1], "reverse_code", migrations.RunPython.noop),
    ):
        # 两条独立分支都要显式回到同一个历史边界，避免分析表依赖安装包功能。
        executor.migrate([
            ("analysis", "0006_remove_analysisresult_generation_and_more"),
            ("media", "0010_singing_experience_schema_barrier"),
        ])
    MigrationRecorder(connection).record_unapplied("media", "0010_singing_experience_schema_barrier")
