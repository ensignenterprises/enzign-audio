package uploads

import (
	"context"
	"errors"
	"net/http"

	"github.com/ensignenterprises/enzign-audio/server/internal/apigen"
	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// UploadHandlers implements the uploads operations of the generated interface.
type UploadHandlers struct{ svc *Service }

// NewHandlers returns the uploads handlers.
func NewHandlers(svc *Service) *UploadHandlers { return &UploadHandlers{svc: svc} }

// problems maps each service error to its HTTP status and problem type.
var problems = map[Error]struct {
	status int
	slug   string
}{
	errForbidden:       {http.StatusForbidden, "upload-forbidden"},
	errRootNotFound:    {http.StatusNotFound, "upload-folder-not-found"},
	errRootUnavailable: {http.StatusConflict, "upload-folder-unavailable"},
	errReadOnly:        {http.StatusConflict, "upload-folder-read-only"},
	errInvalidName:     {http.StatusBadRequest, "upload-invalid-name"},
	errExtension:       {http.StatusBadRequest, "upload-unsupported-type"},
	errSize:            {http.StatusBadRequest, "upload-invalid-size"},
	errNotFound:        {http.StatusNotFound, "upload-not-found"},
	errBusy:            {http.StatusConflict, "upload-busy"},
	errOffset:          {http.StatusConflict, "upload-offset-mismatch"},
	errTooMuch:         {http.StatusBadRequest, "upload-too-long"},
	errIncomplete:      {http.StatusConflict, "upload-incomplete"},
	errCompleted:       {http.StatusConflict, "upload-completed"},
	errTooMany:         {http.StatusConflict, "upload-too-many"},
	errServerFull:      {http.StatusConflict, "upload-server-full"},
	errInvalidContent:  {http.StatusBadRequest, "upload-invalid-content"},
	errUnplayable:      {http.StatusBadRequest, "upload-unplayable"},
	errTwinChanged:     {http.StatusConflict, "upload-offset-mismatch"},
	errNameTaken:       {http.StatusConflict, "upload-name-taken"},
	errChunk:           {http.StatusConflict, "upload-chunk-incomplete"},
}

// problem returns the problem for a service error, or false for an
// unexpected error, which becomes a 500.
func problem(err error) (apigen.Problem, bool) {
	e, ok := errors.AsType[Error](err)
	if !ok {
		return apigen.Problem{}, false
	}
	m := problems[e]
	p := httpx.NewProblem(m.status, "https://github.com/ensignenterprises/enzign-audio/problems/"+m.slug, "")
	detail := string(e)
	p.Detail = &detail
	return p, true
}

// GetUploadPolicy says whether the device may upload, and where.
func (h *UploadHandlers) GetUploadPolicy(ctx context.Context, _ apigen.GetUploadPolicyRequestObject) (apigen.GetUploadPolicyResponseObject, error) {
	p, err := h.svc.Policy(ctx)
	if err != nil {
		if p, ok := problem(err); ok {
			return apigen.GetUploadPolicy403ApplicationProblemPlusJSONResponse{UploadProblemApplicationProblemPlusJSONResponse: apigen.UploadProblemApplicationProblemPlusJSONResponse(p)}, nil
		}
		return nil, err
	}
	out := apigen.UploadPolicy{
		Allowed: p.Allowed, MaxFileBytes: h.svc.opts.MaxFileBytes, ChunkBytes: ChunkBytes,
		Folders: make([]apigen.UploadFolder, 0, len(p.Folders)),
	}
	for _, f := range p.Folders {
		out.Folders = append(out.Folders, apigen.UploadFolder{
			RootId: f.ID, Name: folderName(f.Path), Kind: apigen.LibraryKind(f.Kind), Extensions: f.Extensions,
		})
	}
	return apigen.GetUploadPolicy200JSONResponse(out), nil
}

// CreateUpload starts an upload.
func (h *UploadHandlers) CreateUpload(ctx context.Context, req apigen.CreateUploadRequestObject) (apigen.CreateUploadResponseObject, error) {
	r := Request{RootID: req.Body.RootId, FileName: req.Body.FileName, Size: req.Body.Size}
	if req.Body.Folder != nil {
		r.Folder = *req.Body.Folder
	}
	u, err := h.svc.Create(ctx, r)
	if err == nil {
		return apigen.CreateUpload201JSONResponse(toAPI(u)), nil
	}
	p, ok := problem(err)
	if !ok {
		return nil, err
	}
	switch p.Status {
	case http.StatusBadRequest:
		return apigen.CreateUpload400ApplicationProblemPlusJSONResponse{UploadProblemApplicationProblemPlusJSONResponse: apigen.UploadProblemApplicationProblemPlusJSONResponse(p)}, nil
	case http.StatusForbidden:
		return apigen.CreateUpload403ApplicationProblemPlusJSONResponse(p), nil
	case http.StatusNotFound:
		return apigen.CreateUpload404ApplicationProblemPlusJSONResponse(p), nil
	default:
		return apigen.CreateUpload409ApplicationProblemPlusJSONResponse(p), nil
	}
}

// GetUpload returns an upload's offset.
func (h *UploadHandlers) GetUpload(ctx context.Context, req apigen.GetUploadRequestObject) (apigen.GetUploadResponseObject, error) {
	u, err := h.svc.Get(ctx, req.UploadId)
	if err == nil {
		return apigen.GetUpload200JSONResponse(toAPI(u)), nil
	}
	p, ok := problem(err)
	if !ok {
		return nil, err
	}
	if p.Status == http.StatusForbidden {
		return apigen.GetUpload403ApplicationProblemPlusJSONResponse{UploadProblemApplicationProblemPlusJSONResponse: apigen.UploadProblemApplicationProblemPlusJSONResponse(p)}, nil
	}
	return apigen.GetUpload404ApplicationProblemPlusJSONResponse(p), nil
}

// AppendUpload stores one chunk.
func (h *UploadHandlers) AppendUpload(ctx context.Context, req apigen.AppendUploadRequestObject) (apigen.AppendUploadResponseObject, error) {
	u, err := h.svc.Append(ctx, req.UploadId, req.Params.UploadOffset, req.Body)
	if err == nil {
		return apigen.AppendUpload200JSONResponse(toAPI(u)), nil
	}
	p, ok := problem(err)
	if !ok {
		return nil, err
	}
	switch p.Status {
	case http.StatusBadRequest:
		return apigen.AppendUpload400ApplicationProblemPlusJSONResponse{UploadProblemApplicationProblemPlusJSONResponse: apigen.UploadProblemApplicationProblemPlusJSONResponse(p)}, nil
	case http.StatusForbidden:
		return apigen.AppendUpload403ApplicationProblemPlusJSONResponse(p), nil
	case http.StatusNotFound:
		return apigen.AppendUpload404ApplicationProblemPlusJSONResponse(p), nil
	default:
		return apigen.AppendUpload409ApplicationProblemPlusJSONResponse(p), nil
	}
}

// CancelUpload discards an upload.
func (h *UploadHandlers) CancelUpload(ctx context.Context, req apigen.CancelUploadRequestObject) (apigen.CancelUploadResponseObject, error) {
	err := h.svc.Cancel(ctx, req.UploadId)
	if err == nil {
		return apigen.CancelUpload204Response{}, nil
	}
	p, ok := problem(err)
	if !ok {
		return nil, err
	}
	switch p.Status {
	case http.StatusForbidden:
		return apigen.CancelUpload403ApplicationProblemPlusJSONResponse{UploadProblemApplicationProblemPlusJSONResponse: apigen.UploadProblemApplicationProblemPlusJSONResponse(p)}, nil
	case http.StatusNotFound:
		return apigen.CancelUpload404ApplicationProblemPlusJSONResponse(p), nil
	default:
		return apigen.CancelUpload409ApplicationProblemPlusJSONResponse(p), nil
	}
}

// CompleteUpload checks the file and adds it to the library folder.
func (h *UploadHandlers) CompleteUpload(ctx context.Context, req apigen.CompleteUploadRequestObject) (apigen.CompleteUploadResponseObject, error) {
	u, err := h.svc.Complete(ctx, req.UploadId)
	if err == nil {
		return apigen.CompleteUpload200JSONResponse(toAPI(u)), nil
	}
	p, ok := problem(err)
	if !ok {
		return nil, err
	}
	switch p.Status {
	case http.StatusBadRequest:
		return apigen.CompleteUpload400ApplicationProblemPlusJSONResponse{UploadProblemApplicationProblemPlusJSONResponse: apigen.UploadProblemApplicationProblemPlusJSONResponse(p)}, nil
	case http.StatusForbidden:
		return apigen.CompleteUpload403ApplicationProblemPlusJSONResponse(p), nil
	case http.StatusNotFound:
		return apigen.CompleteUpload404ApplicationProblemPlusJSONResponse(p), nil
	default:
		return apigen.CompleteUpload409ApplicationProblemPlusJSONResponse(p), nil
	}
}

func toAPI(u Upload) apigen.Upload {
	out := apigen.Upload{
		Id: u.ID, RootId: u.RootID, Path: u.Path, Size: u.Size, Offset: u.Offset,
		Completed: u.Completed, ExpiresAt: u.ExpiresAt.UTC(),
	}
	if u.Completed {
		out.Indexed, out.Existing = &u.Indexed, &u.Existing
		if u.ScanID != "" {
			out.ScanId = &u.ScanID
		}
	}
	return out
}
