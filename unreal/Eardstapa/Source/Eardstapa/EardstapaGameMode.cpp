#include "EardstapaGameMode.h"

#include "Companion.h"
#include "Engine/World.h"
#include "Film.h"
#include "Viewer.h"

AEardstapaGameMode::AEardstapaGameMode()
{
	DefaultPawnClass = AViewer::StaticClass();
	HUDClass = AViewerHud::StaticClass();
}

void AEardstapaGameMode::BeginPlay()
{
	Super::BeginPlay();
	GetWorld()->SpawnActor<ACompanion>();
	GetWorld()->SpawnActor<AFilm>();
}
