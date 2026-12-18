from django.db import migrations, models
from django.db.migrations.exceptions import IrreversibleError


def reject_reverse(apps, schema_editor):
    raise IrreversibleError("录音时长和音乐反馈不可隐式丢弃")


class Migration(migrations.Migration):
    dependencies = [
        ("analysis", "0006_remove_analysisresult_generation_and_more"),
        ("media", "0010_singing_experience_schema_barrier"),
    ]
    operations = [
        migrations.AddField(
            model_name="analysisresult",
            name="recording_duration_ms",
            field=models.PositiveIntegerField(blank=True, null=True),
        ),
        migrations.AddField(
            model_name="analysisresult",
            name="music_feedback",
            field=models.JSONField(blank=True, null=True),
        ),
        migrations.RunPython(migrations.RunPython.noop, reject_reverse),
    ]
