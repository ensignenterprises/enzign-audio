package media

import (
	"context"
	"errors"
	"math"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// GetTrackWaveform returns one minute of audio levels plus overlap for seeking.
func (h *StreamingHandlers) GetTrackWaveform(ctx context.Context, req apigen.GetTrackWaveformRequestObject) (apigen.GetTrackWaveformResponseObject, error) {
	start := req.Params.StartMs
	// FFmpeg represents timestamps in signed microseconds.
	if start < 0 || start%60000 != 0 || start > math.MaxInt64/1000-62000 {
		problem := httpx.NewProblem(http.StatusBadRequest, "", "Expected a whole-minute audio offset")
		return apigen.GetTrackWaveform400ApplicationProblemPlusJSONResponse{LibraryProblemApplicationProblemPlusJSONResponse: apigen.LibraryProblemApplicationProblemPlusJSONResponse(problem)}, nil
	}
	wave, err := h.service.waveform(ctx, req.TrackId, start)
	switch {
	case err == nil:
		return privateWaveform(wave), nil
	case errors.Is(err, ErrNotFound):
		return apigen.GetTrackWaveform404ApplicationProblemPlusJSONResponse(httpx.NewProblem(http.StatusNotFound, "", ErrNotFound.Error())), nil
	case errors.Is(err, ErrChanged):
		return apigen.GetTrackWaveform409ApplicationProblemPlusJSONResponse(httpx.NewProblem(http.StatusConflict, "", ErrChanged.Error())), nil
	default:
		return apigen.GetTrackWaveform503ApplicationProblemPlusJSONResponse(httpx.NewProblem(http.StatusServiceUnavailable, "", "Audio analysis unavailable")), nil
	}
}

type privateWaveform apigen.GetTrackWaveform200JSONResponse

func (w privateWaveform) VisitGetTrackWaveformResponse(writer http.ResponseWriter) error {
	writer.Header().Set("Cache-Control", "private, no-store")
	return apigen.GetTrackWaveform200JSONResponse(w).VisitGetTrackWaveformResponse(writer)
}
