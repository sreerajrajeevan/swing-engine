"""V11 dataset binding for the frozen V1 portfolio feed; execution is inherited unchanged."""
from CrossSectionalRelativeStrengthV1V8Adapter import V8Feed
from DevelopmentSeverityV11Reader import V11_FINGERPRINT


class V11Feed(V8Feed):
    """Reuse the frozen V8 feed transformations over the guarded V11 reader."""

    def __init__(self, reader, sessions, end_date):
        if reader.fingerprint != V11_FINGERPRINT:
            raise ValueError("V11 guarded reader fingerprint differs from the frozen dataset")
        super().__init__(reader, sessions, end_date)
