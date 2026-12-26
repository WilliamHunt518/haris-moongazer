#include "EardstapaGameMode.h"

#include "Companion.h"
#include "Dataset.h"
#include "Engine/World.h"
#include "Film.h"
#include "Manners.h"
#include "Misc/CommandLine.h"
#include "Misc/Parse.h"
#include "Panels.h"
#include "Viewer.h"

AEardstapaGameMode::AEardstapaGameMode()
{
	DefaultPawnClass = AViewer::StaticClass();
	HUDClass = APanels::StaticClass();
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
	FString Film;
	if (Pictures <= 0 && !FParse::Value(FCommandLine::Get(), TEXT("Film="), Film)) // those go at a pace of their own
	{
		GetWorld()->SpawnActor<AManners>();
	}
	GetWorld()->SpawnActor<AFilm>();
}
