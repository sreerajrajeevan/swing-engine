"""V9 dataset binding for the frozen V1 portfolio feed; execution is inherited unchanged."""
from CrossSectionalRelativeStrengthV1V8Adapter import V8Feed
from DevelopmentSeverityV9Reader import V9_FINGERPRINT


class V9Feed(V8Feed):
    """Reuse the frozen V8 feed transformations over the guarded V9 reader."""

    def __init__(self, reader, sessions, end_date):
        if reader.fingerprint != V9_FINGERPRINT:
            raise ValueError("V9 guarded reader fingerprint differs from the frozen dataset")
        super().__init__(reader, sessions, end_date)
