import datetime
import pathlib
import sys
import unittest
from decimal import Decimal
from fractions import Fraction

TOOLS = pathlib.Path(__file__).parents[1]
sys.path.insert(0, str(TOOLS))
from BuildDevelopmentV5 import parse_targeted_bc_payload
from DevelopmentSeverityReader import adjusted_prices


class V5TargetedEvidenceTest(unittest.TestCase):
    def test_only_exact_jayagrogn_bonus_rows_are_selected_and_hashed(self):
        payload = (
            b"SERIES,SYMBOL,NAME,RECORD,START,END,EXDATE,NDSTART,NDEND,PURPOSE\r\n"
            b"EQ,OTHER,Unrelated,02/08/2017,,,,,,BONUS 1:1\r\n"
            b"EQ,JAYAGROGN,Jayant Agro Organics Ltd.,02/08/2017, , ,01/08/2017, , ,BONUS 1:1                \r\n"
            b"BE,JAYAGROGN,Jayant Agro Organics Ltd.,02/08/2017, , ,01/08/2017, , ,DIVIDEND\r\n"
        )
        result = parse_targeted_bc_payload("PR310717.zip", "2017-07-31", "Bc310717.csv", payload, "a" * 64)
        self.assertEqual(1, len(result))
        self.assertEqual("JAYAGROGN", result[0]["symbol"])
        self.assertEqual("EQ", result[0]["series"])
        self.assertEqual("BONUS 1:1                ", result[0]["purpose_raw"])
        import hashlib
        self.assertEqual(hashlib.sha256(result[0]["raw_row"].encode()).hexdigest(), result[0]["row_sha256"])
        self.assertEqual(64, len(result[0]["member_sha256"]))


class V5CausalAdjustmentTest(unittest.TestCase):
    def setUp(self):
        self.raw = [
            {"security_id": "sec", "trade_date": datetime.date(2017, 7, 31), "open": Decimal("100"),
             "high": Decimal("104"), "low": Decimal("99"), "close": Decimal("102"), "prev_close": Decimal("98")},
            {"security_id": "sec", "trade_date": datetime.date(2017, 8, 1), "open": Decimal("52"),
             "high": Decimal("54"), "low": Decimal("50"), "close": Decimal("53"), "prev_close": Decimal("102")},
        ]
        self.factor = [{"action_id": "bonus", "security_id": "sec", "ex_date": "2017-08-01",
                        "first_observed_session": "2017-07-31", "numerator": 1, "denominator": 2}]

    def test_as_of_before_ex_date_keeps_every_available_price_raw(self):
        result = adjusted_prices(self.raw, self.factor, "2017-07-31")
        self.assertEqual(1, len(result))
        self.assertEqual(Decimal("102"), result[0]["close"])

    def test_as_of_on_ex_date_adjusts_only_pre_ex_date_prices(self):
        result = adjusted_prices(self.raw, self.factor, "2017-08-01")
        self.assertEqual(2, len(result))
        self.assertEqual(Decimal("51"), result[0]["close"])
        self.assertEqual(Decimal("50"), result[0]["open"])
        self.assertEqual(Decimal("53"), result[1]["close"])
        self.assertEqual(Decimal("52"), result[1]["open"])


def sha256(text):
    import hashlib
    return hashlib.sha256(text.encode()).hexdigest()


if __name__ == "__main__":
    unittest.main()
