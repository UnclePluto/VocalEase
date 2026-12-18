from django.shortcuts import get_object_or_404
from drf_spectacular.utils import extend_schema
from rest_framework.views import APIView
from rest_framework import serializers
from .views import PatientCatalogPermission, PatientSongDetailView

from apps.accounts.views import api_response
from common.api.permissions import IsAdminNamespaceUser, MustChangePasswordPermission
from common.api.schema import ApiEnvelopeSerializer

from .resources import read_song_lyrics, read_versioned_lyrics, update_song_resources
from .selectors import songs_for_admin
from .serializers import SongReadSerializer, SongResourcesUpdateSerializer


class AdminSongResourcesView(APIView):
    permission_classes = [IsAdminNamespaceUser, MustChangePasswordPermission]

    @extend_schema(request=SongResourcesUpdateSerializer, responses={200: ApiEnvelopeSerializer})
    def patch(self, request, song_id):
        serializer = SongResourcesUpdateSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        song = update_song_resources(actor=request.user, request_id=request.request_id, song=get_object_or_404(songs_for_admin(), pk=song_id), **serializer.validated_data)
        return api_response(data=SongReadSerializer(song).data, request_id=request.request_id)


class AdminSongLyricsView(APIView):
    permission_classes = [IsAdminNamespaceUser, MustChangePasswordPermission]

    @extend_schema(responses={200: ApiEnvelopeSerializer})
    def get(self, request, song_id):
        song = get_object_or_404(songs_for_admin(), pk=song_id)
        return api_response(data={"lines": read_song_lyrics(song=song)}, request_id=request.request_id)


class LyricLineSerializer(serializers.Serializer):
    time_ms = serializers.IntegerField(min_value=0)
    text = serializers.CharField(allow_blank=True)


class SongLyricsDataSerializer(serializers.Serializer):
    lines = LyricLineSerializer(many=True)
    lyrics_fingerprint = serializers.CharField(required=False)


class SongLyricsEnvelopeSerializer(ApiEnvelopeSerializer):
    data = SongLyricsDataSerializer()


class PatientSongLyricsView(APIView):
    permission_classes = [PatientCatalogPermission, MustChangePasswordPermission]

    @extend_schema(responses={200: SongLyricsEnvelopeSerializer})
    def get(self, request, song_id):
        song = PatientSongDetailView().get_object(song_id)
        if not song.lyrics_asset_id:
            return api_response(data={"lines": []}, request_id=request.request_id)
        lines, version = read_versioned_lyrics(song=song)
        return api_response(data={"lines": lines, "lyrics_fingerprint": version}, request_id=request.request_id)
