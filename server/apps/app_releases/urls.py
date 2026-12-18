from django.urls import path

from .views import LatestReleaseView, ReleaseListView, ReleasePublishView, ReleaseUploadView, ReleaseWithdrawView


admin_urlpatterns = [
    path("", ReleaseListView.as_view(), name="app-release-list"),
    path("<uuid:release_id>/upload-grant/", ReleaseUploadView.as_view(), name="app-release-upload"),
    path("<uuid:release_id>/publish/", ReleasePublishView.as_view(), name="app-release-publish"),
    path("<uuid:release_id>/withdraw/", ReleaseWithdrawView.as_view(), name="app-release-withdraw"),
]
public_urlpatterns = [path("latest/", LatestReleaseView.as_view(), name="app-release-latest")]
