#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Manners.generated.h"

/**
 * Leaves room for the browser and HARIS on the same computer. Uncapped, the window alone would take the whole graphics card.
 * A window that nobody can see, as it is minimised or lies wholly behind others, isn't drawn. The cameras go on.
 * Command line: -MaxFps=30 for the window and all else, -BackFps= for another number while another program is in front,
 * -Minimised to start so, -NoView for no picture in the window at all, and -NormalPriority not to give way to other programs.
 */
UCLASS()
class AManners : public AActor
{
	GENERATED_BODY()

public:
	AManners();
	virtual void BeginPlay() override;
	virtual void Tick(float DeltaSeconds) override;

	/** Whether the window shows the world. Without it nothing draws what is only asked for "with the next frame". */
	static bool IsWorldShown(const UWorld* World);

private:
	void GiveWay() const;
	bool IsSeen();

	int32 Front = 30;
	int32 Back = 0;
	int32 Now = 0;
	bool bNoView = false;
	bool bMinimise = false;
	bool bSeen = true;
	double LookAgain = 0;
};
