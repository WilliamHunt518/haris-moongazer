#include "EardstapaGameMode.h"

#include "Companion.h"
#include "Engine/World.h"
#include "GameFramework/SpectatorPawn.h"

AEardstapaGameMode::AEardstapaGameMode()
{
	DefaultPawnClass = ASpectatorPawn::StaticClass();
}

void AEardstapaGameMode::BeginPlay()
{
	Super::BeginPlay();
	GetWorld()->SpawnActor<ACompanion>();
}
