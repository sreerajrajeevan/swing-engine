"""V10 dataset binding for the frozen V1 portfolio feed; execution is inherited unchanged."""
from CrossSectionalRelativeStrengthV1V8Adapter import V8Feed
from DevelopmentSeverityV10Reader import V10_FINGERPRINT


class V10Feed(V8Feed):
    """Reuse the frozen V8 feed transformations over the guarded V10 reader."""

    def __init__(self, reader, sessions, end_date):
        if reader.fingerprint != V10_FINGERPRINT:
            raise ValueError("V10 guarded reader fingerprint differs from the frozen dataset")
        super().__init__(reader, sessions, end_date)
