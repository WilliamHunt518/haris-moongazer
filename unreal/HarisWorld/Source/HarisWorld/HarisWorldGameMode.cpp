#include "HarisWorldGameMode.h"

#include "Companion.h"
#include "Engine/World.h"
#include "GameFramework/SpectatorPawn.h"

AHarisWorldGameMode::AHarisWorldGameMode()
{
	DefaultPawnClass = ASpectatorPawn::StaticClass();
}

void AHarisWorldGameMode::BeginPlay()
{
	Super::BeginPlay();
	GetWorld()->SpawnActor<ACompanion>();
}
