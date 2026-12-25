#pragma once

#include "CoreMinimal.h"
#include "GameFramework/GameModeBase.h"
#include "HarisWorldGameMode.generated.h"

/** Starts the companion, with a viewer who flies freely (WASD, E and Q, mouse). */
UCLASS()
class AHarisWorldGameMode : public AGameModeBase
{
	GENERATED_BODY()

public:
	AHarisWorldGameMode();
	virtual void BeginPlay() override;
};
