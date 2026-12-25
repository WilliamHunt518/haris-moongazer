#include "EardstapaGameMode.h"

#include "Companion.h"
#include "Dataset.h"
#include "Engine/World.h"
#include "Film.h"
#include "Misc/CommandLine.h"
#include "Misc/Parse.h"
#include "Viewer.h"

AEardstapaGameMode::AEardstapaGameMode()
{
	DefaultPawnClass = AViewer::StaticClass();
	HUDClass = AViewerHud::StaticClass();
}

void AEardstapaGameMode::BeginPlay()
{
	Super::BeginPlay();
	ACompanion* Companion = GetWorld()->SpawnActor<ACompanion>();
	int32 Pictures = 0;
	if (FParse::Value(FCommandLine::Get(), TEXT("Dataset="), Pictures) && Pictures > 0)
	{
		GetWorld()->SpawnActor<ADataset>()->With = Companion;
	}
	GetWorld()->SpawnActor<AFilm>();
}
