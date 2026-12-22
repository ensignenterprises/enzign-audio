package media

import (
	"context"
	"errors"
	"math"
	"net/http"
	"time"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

const cleanVoice = "clean"

// PrepareCleanVoice starts cleaning a recording where its listener is.
func (h *StreamingHandlers) PrepareCleanVoice(ctx context.Context, req apigen.PrepareCleanVoiceRequestObject) (apigen.PrepareCleanVoiceResponseObject, error) {
	if req.Body == nil || req.Body.PositionMs < 0 || req.Body.PositionMs > math.MaxInt64/int64(time.Millisecond) {
		problem := httpx.NewProblem(http.StatusBadRequest, "", "Expected a position in the recording")
		return apigen.PrepareCleanVoice400ApplicationProblemPlusJSONResponse{LibraryProblemApplicationProblemPlusJSONResponse: apigen.LibraryProblemApplicationProblemPlusJSONResponse(problem)}, nil
	}
	if !h.service.CleansVoices() {
		return apigen.PrepareCleanVoice503ApplicationProblemPlusJSONResponse(httpx.NewProblem(http.StatusServiceUnavailable, "", "This server can't clean voices")), nil
	}
	ready, err := h.service.voice.prepare(ctx, req.TrackId, time.Duration(req.Body.PositionMs)*time.Millisecond)
	switch {
	case err == nil:
		return apigen.PrepareCleanVoice200JSONResponse{Ready: ready}, nil
	case errors.Is(err, ErrNotFound):
		return apigen.PrepareCleanVoice404ApplicationProblemPlusJSONResponse(httpx.NewProblem(http.StatusNotFound, "", ErrNotFound.Error())), nil
	case errors.Is(err, ErrChanged):
		return apigen.PrepareCleanVoice409ApplicationProblemPlusJSONResponse(httpx.NewProblem(http.StatusConflict, "", ErrChanged.Error())), nil
	default:
		return apigen.PrepareCleanVoice503ApplicationProblemPlusJSONResponse(httpx.NewProblem(http.StatusServiceUnavailable, "", errVoice.Error())), nil
	}
}
