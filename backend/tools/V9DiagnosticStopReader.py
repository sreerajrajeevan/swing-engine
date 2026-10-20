"""Read-only circuit breaker for a bounded V9 diagnostic replay."""
from datetime import date, timedelta


class DiagnosticStopBeforeSession(RuntimeError):
    """Raised before the delegate can return rows at or after the stop date."""

    def __init__(self, requestedSession, stopBeforeSession):
        self.requestedSession = _as_date(requestedSession)
        self.stopBeforeSession = _as_date(stopBeforeSession)
        super().__init__(
            "Diagnostic stop before {} (requested {})".format(
                self.stopBeforeSession.isoformat(), self.requestedSession.isoformat()))


def _as_date(value):
    if isinstance(value, date):
        return value
    return date.fromisoformat(str(value))


class V9DiagnosticStopReader:
    """Delegate unchanged before the boundary and fail closed at the boundary."""

    def __init__(self, reader, stopBeforeSession):
        self._reader = reader
        self.stopBeforeSession = _as_date(stopBeforeSession)
        self.fingerprint = reader.fingerprint

    def read(self, start, end, kind="universe"):
        start, end = _as_date(start), _as_date(end)
        if end < start:
            raise ValueError("Invalid diagnostic read range")
        if end >= self.stopBeforeSession:
            requested = max(start, self.stopBeforeSession)
            raise DiagnosticStopBeforeSession(requested, self.stopBeforeSession)
        return self._reader.read(start, end, kind)

    def factors(self, as_of):
        as_of = _as_date(as_of)
        if as_of >= self.stopBeforeSession:
            raise DiagnosticStopBeforeSession(as_of, self.stopBeforeSession)
        return self._reader.factors(as_of)

    def close(self):
        return self._reader.close()


class V9DiagnosticStopFeed:
    """Bound the frozen V9 feed, then trigger the reader circuit breaker."""

    def __init__(self, frozenV9Feed, reader, stopBeforeSession):
        self._feed = frozenV9Feed
        self.reader = reader
        self.stopBeforeSession = _as_date(stopBeforeSession)

    def __getattr__(self, name):
        return getattr(self._feed, name)

    def days(self, start, end):
        start, end = _as_date(start), _as_date(end)
        if start >= self.stopBeforeSession:
            self.reader.read(start, start, "prices")
        boundedEnd = min(end, self.stopBeforeSession - timedelta(days=1))
        yield from self._feed.days(start, boundedEnd)
        if end >= self.stopBeforeSession:
            # The frozen feed has now yielded every session through the prior
            # session. This exact attempted read raises before the delegate is
            # called and before the simulator can process the stop session.
            self.reader.read(self.stopBeforeSession, self.stopBeforeSession, "prices")
