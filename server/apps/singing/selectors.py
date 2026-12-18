from django.db.models import Prefetch

from apps.analysis.models import AnalysisTask

from .models import SessionMedia, SingingSession


def _session_queryset(include_media):
    if not include_media:
        # 历史页使用快照。每条会话可能有 1 MB 播放锚点，只在详情页读取。
        return SingingSession.objects.defer("playback_metadata", "playback_alignment")
    return SingingSession.objects.select_related(
        "patient", "song", "song__accompaniment_asset", "playback_accompaniment_asset", "treatment_plan"
    ).prefetch_related(Prefetch(
        "media_bindings",
        queryset=SessionMedia.objects.select_related("asset").order_by("media_type"),
    ))


def sessions_for_patient(*, patient_id, created_from=None, created_to=None, include_media=False):
    queryset = _session_queryset(include_media).filter(patient_id=patient_id)
    if created_from:
        queryset = queryset.filter(created_at__date__gte=created_from)
    if created_to:
        queryset = queryset.filter(created_at__date__lte=created_to)
    return queryset


def sessions_for_admin(*, patient_id=None, status="", created_from=None, created_to=None, include_media=False):
    queryset = _session_queryset(include_media)
    if patient_id:
        queryset = queryset.filter(patient_id=patient_id)
    if status:
        queryset = queryset.filter(status=status)
    if created_from:
        queryset = queryset.filter(created_at__date__gte=created_from)
    if created_to:
        queryset = queryset.filter(created_at__date__lte=created_to)
    return queryset


def attach_analysis_details(session: SingingSession) -> SingingSession:
    session.prefetched_analysis_tasks = list(AnalysisTask.objects.filter(
        target_type=AnalysisTask.TargetType.SINGING_SESSION,
        target_id=session.id,
        generation=session.analysis_generation,
    ).select_related("analysis_result").prefetch_related("time_series").order_by("task_type"))
    return session
