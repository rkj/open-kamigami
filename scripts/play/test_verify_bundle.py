import hashlib
import unittest
from unittest.mock import patch
from verify_bundle import verify_signers


class BundleSignerTest(unittest.TestCase):
    def test_all_signers_must_match_the_recorded_certificate(self):
        pem1 = "-----BEGIN CERTIFICATE-----\nfixture-one\n-----END CERTIFICATE-----"
        pem2 = "-----BEGIN CERTIFICATE-----\nfixture-two\n-----END CERTIFICATE-----"
        with patch("verify_bundle.SIGNER_SHA256", hashlib.sha256(b"trusted").hexdigest()):
            with patch("verify_bundle.ssl.PEM_cert_to_DER_cert", side_effect=[b"trusted", b"other"]):
                with self.assertRaises(ValueError):
                    verify_signers(pem1 + pem2)
            with patch("verify_bundle.ssl.PEM_cert_to_DER_cert", return_value=b"trusted"):
                verify_signers(pem1)

    def test_missing_signer_is_rejected(self):
        with self.assertRaises(ValueError):
            verify_signers("")


if __name__ == "__main__":
    unittest.main()
