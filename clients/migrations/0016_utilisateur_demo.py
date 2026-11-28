from django.db import migrations, models


class Migration(migrations.Migration):
    dependencies = [
        ("clients", "0015_codeverification"),
    ]

    operations = [
        migrations.AddField(
            model_name="utilisateur",
            name="demo",
            field=models.BooleanField(
                default=False,
                help_text=(
                    "Compte de démonstration (présentations, relecteurs des stores) : l'appli propose alors un écran "
                    "pour SIMULER sa position dans une zone à risque. Ses alertes ne sont ni enregistrées (rapports "
                    "d'alerte) ni doublées par un SMS ; il n'est ni relancé (appli silencieuse) ni averti d'une "
                    "protection dégradée ; et son contrat est ignoré (l'appli est active en permanence). "
                    "À n'activer que sur des comptes sans données personnelles réelles."
                ),
            ),
        ),
    ]
