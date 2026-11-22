/**
 * API error handling.
 *
 * The backend returns `{ detail, code, point? }` for every error. The
 * frontend owns the user-facing wording, so each code is mapped to a short,
 * actionable sentence here. Unknown codes fall back to `detail` (when it is a
 * string) and finally to a generic message — never to "[object Object]".
 */

const POINT_NAMES = Object.freeze({
    start: 'start point',
    end: 'destination',
});

const GENERIC_MESSAGE = 'Something went wrong. Please try again.';

export class ApiError extends Error {
    constructor({ status = 0, code = null, detail = null, point = null } = {}) {
        const info = { status, code, detail, point };
        super(friendlyErrorMessage(info));
        this.name = 'ApiError';
        Object.assign(this, info);
    }
}

export function isAbortError(err) {
    return err?.name === 'AbortError';
}

function codeFromStatus(status) {
    if (status === 504) return 'timeout';
    if (status === 503) return 'upstream_unavailable';
    if (status === 422) return 'invalid_input';
    if (status >= 500) return 'internal_error';
    return null;
}

/** Build an ApiError from a non-OK fetch Response. */
export async function errorFromResponse(resp) {
    let body = null;
    try {
        body = await resp.json();
    } catch {
        body = null;
    }

    let code = typeof body?.code === 'string' ? body.code : null;
    let point = typeof body?.point === 'string' ? body.point : null;
    let detail = body?.detail ?? null;

    if (Array.isArray(detail)) {
        // Classic FastAPI validation error: a list of {loc, msg, type} objects.
        code = code ?? 'invalid_input';
        detail = null;
    } else if (detail && typeof detail === 'object') {
        // HTTPException(detail={...}) nests the payload one level deeper.
        code = code ?? (typeof detail.code === 'string' ? detail.code : null);
        point = point ?? (typeof detail.point === 'string' ? detail.point : null);
        detail = typeof detail.detail === 'string' ? detail.detail : null;
    } else if (typeof detail !== 'string') {
        detail = null;
    }

    if (!code && !detail) code = codeFromStatus(resp.status);

    return new ApiError({ status: resp.status, code, detail, point });
}

/** Wrap a fetch() rejection; aborts are re-thrown untouched. */
export function errorFromFetchFailure(err) {
    if (isAbortError(err)) return err;
    return new ApiError({ code: 'network' });
}

export function friendlyErrorMessage({ code, detail, point } = {}) {
    const where = POINT_NAMES[point];

    switch (code) {
        case 'invalid_input':
            return "The route request wasn't valid. Please set the start and destination again.";
        case 'outside_area':
            return where
                ? `The ${where} is outside Germany. Routing is available within Germany only.`
                : 'Routing is available within Germany only.';
        case 'point_not_found':
            return `No cycleable road near the ${where ?? 'selected point'}. Move it closer to a street or path.`;
        case 'no_route':
            return "These points aren't connected by a cycling route — one may be on an island or only reachable by ferry. Try a different point.";
        case 'route_too_long':
            return 'The start and destination are too far apart. Choose points closer together.';
        case 'timeout':
            return 'Calculating this route took too long. Try again, or choose points closer together.';
        case 'busy':
            return 'The routing server is busy right now. Please try again in a moment.';
        case 'upstream_unavailable':
            return 'The routing engine is currently unavailable. Please try again later.';
        case 'internal_error':
            return 'Something went wrong on the server. Please try again.';
        case 'network':
            return "Can't reach the server. Check your connection and try again.";
        default:
            break;
    }

    if (typeof detail === 'string' && detail.trim()) return detail.trim();
    return GENERIC_MESSAGE;
}

/** User-facing message for any thrown value. */
export function toUserMessage(err) {
    if (err instanceof ApiError) return err.message;
    return GENERIC_MESSAGE;
}
