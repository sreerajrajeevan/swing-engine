import unittest
from fractions import Fraction

from BuildDevelopmentV9 import exact_entitlement


class DevelopmentV9EntitlementTest(unittest.TestCase):
    def test_one_to_three_bonus_keeps_exact_rational_entitlement(self):
        self.assertEqual(Fraction(4, 1), exact_entitlement(3))
        self.assertEqual(Fraction(8, 3), exact_entitlement(2))

    def test_unknown_frozen_position_quantity_is_not_guessed(self):
        self.assertIsNone(exact_entitlement(None))


if __name__ == "__main__":
    unittest.main()
