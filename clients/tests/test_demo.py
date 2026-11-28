from datetime import timedelta

from django.utils import timezone

from clients.models import AlertReport, NotificationLog, Utilisateur
from clients.tests.test_rapports import _ContactFixtures
from clients.watchdog import utilisateurs_en_silence


class CompteDemoTests(_ContactFixtures):
    """Compte de démonstration (Utilisateur.demo) : l'appli propose de simuler sa position ; rien de ce
    qu'il fait ne doit polluer le journal de preuve ni envoyer de SMS."""

    def _passer_en_demo(self):
        self.utilisateur.demo = True
        self.utilisateur.save(update_fields=["demo"])

    def test_la_reponse_indique_si_le_compte_est_de_demonstration(self):
        self.assertIs(self._contact().json()["demo"], False)

        self._passer_en_demo()

        self.assertIs(self._contact().json()["demo"], True)

    def test_les_rapports_d_un_compte_demo_sont_acquittes_sans_etre_enregistres(self):
        self._passer_en_demo()
        rapport = self._rapport()

        reponse = self._contact(rapports=[rapport])

        self.assertEqual(reponse.json()["rapports_recus"], [rapport["id"]])
        self.assertFalse(AlertReport.objects.exists())
        self.assertFalse(NotificationLog.objects.exists())  # pas de SMS de sauvegarde

    def test_un_compte_normal_enregistre_bien_ses_rapports(self):
        # Témoin des tests précédents : sans le drapeau, le même contact enregistre et envoie le SMS.
        self._contact(rapports=[self._rapport()])

        self.assertEqual(AlertReport.objects.count(), 1)
        self.assertEqual(NotificationLog.objects.count(), 1)

    def test_pas_d_avertissement_de_protection_degradee_pour_un_compte_demo(self):
        sante = {"localisation_toujours": False, "notifications_autorisees": False}
        self._passer_en_demo()

        self._contact(sante=sante)

        self.assertFalse(
            NotificationLog.objects.filter(
                type_notification=NotificationLog.TypeNotification.PROTECTION_DEGRADEE
            ).exists()
        )

    def test_un_compte_demo_n_est_jamais_relance_pour_silence(self):
        ancien = timezone.now() - timedelta(days=30)
        Utilisateur.objects.filter(pk=self.utilisateur.pk).update(last_contact_at=ancien)

        # Témoin : un compte normal silencieux depuis 30 jours serait relancé.
        self.assertIn(self.utilisateur.pk, [u.pk for u in utilisateurs_en_silence()])

        Utilisateur.objects.filter(pk=self.utilisateur.pk).update(demo=True)

        self.assertNotIn(self.utilisateur.pk, [u.pk for u in utilisateurs_en_silence()])
